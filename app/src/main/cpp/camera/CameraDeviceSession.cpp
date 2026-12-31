#include "camera/CameraDeviceSession.h"
#include "camera/ShotHandover.h"
#include "camera/VendorCameraGate.h"

#include <camera/NdkCameraMetadataTags.h>
#include <sys/system_properties.h>

#include <algorithm>
#include <cstdio>
#include <chrono>
#include <cmath>
#include <cstdlib>
#include <condition_variable>
#include <mutex>
#include <sstream>
#include <stdexcept>
#include <thread>
#include <utility>

#include "camera/CameraControlCapabilities.h"
#include "camera/CameraDiscovery.h"
#include "camera/CameraKeyInjection.h"
#include "camera/CompanionStreamSize.h"
#include "camera/JavaCameraDriver.h"
#include "camera/NdkCameraDriver.h"
#include "camera/VendorGatePreset.h"
#include "diagnostics/logging/RuntimeTraceRecorder.h"
#include "geometry/CfaPattern.h"
#include "metadata/CameraMetadataReader.h"
#include "camera/CameraMetadataTags.h"

namespace rawrcam::camera {
namespace {
bool ok(int status) { return status == ACAMERA_OK; }
bool afStillHold() {
    char value[PROP_VALUE_MAX] = {};
    return __system_property_get("debug.rawr.af_still_hold", value) > 0 && value[0] == '1';
}
std::string statusText(int status) { return std::to_string(status); }

// Detached device closes still in flight. ACameraDevice_close runs on its own thread so a wedged HAL cannot
// stall teardown, but opening the next camera while one is still closing makes some HALs (MediaTek) refuse with
// MAX_CAMERA_IN_USE. open() waits for these, bounded, before it tries.
std::mutex gPendingCloseMutex;
std::condition_variable gPendingCloseCv;
int gPendingCloses = 0;

// Total time open() may spend waiting for closes and retrying an "in use" refusal.
constexpr std::chrono::milliseconds kOpenBudget{2500};
constexpr std::chrono::milliseconds kOpenRetryInitial{40};
constexpr std::chrono::milliseconds kOpenRetryMax{400};

// Cameras that could share this camera's sensor: its logical camera's physical ids, then every listed id.
std::vector<std::string> sensorSiblingIds(ACameraManager* manager, const ACameraMetadata* chars, const std::string& self) {
    std::vector<std::string> ids;
    const auto add = [&](const std::string& id) {
        if (!id.empty() && id != self && std::find(ids.begin(), ids.end(), id) == ids.end()) ids.push_back(id);
    };
    ACameraMetadata_const_entry physical{};
    if (ACameraMetadata_getConstEntry(chars, ACAMERA_LOGICAL_MULTI_CAMERA_PHYSICAL_IDS, &physical) == ACAMERA_OK &&
        physical.data.u8) {
        std::string current;
        for (uint32_t i = 0; i < physical.count; ++i) {
            if (physical.data.u8[i] == 0) { add(current); current.clear(); }
            else current += char(physical.data.u8[i]);
        }
        add(current);
    }
    ACameraIdList* list = nullptr;
    if (ACameraManager_getCameraIdList(manager, &list) == ACAMERA_OK && list) {
        for (int i = 0; i < list->numCameras; ++i) add(list->cameraIds[i]);
        ACameraManager_deleteCameraIdList(list);
    }
    return ids;
}

// Same sensor: same pixel array, same first focal length (the HAL's own 1x physical camera).
bool sameSensor(const ACameraMetadata* a, const ACameraMetadata* b) {
    ACameraMetadata_const_entry pa{}, pb{}, fa{}, fb{};
    if (ACameraMetadata_getConstEntry(a, ACAMERA_SENSOR_INFO_PIXEL_ARRAY_SIZE, &pa) != ACAMERA_OK ||
        ACameraMetadata_getConstEntry(b, ACAMERA_SENSOR_INFO_PIXEL_ARRAY_SIZE, &pb) != ACAMERA_OK ||
        pa.count < 2 || pb.count < 2 || pa.data.i32[0] != pb.data.i32[0] || pa.data.i32[1] != pb.data.i32[1])
        return false;
    if (ACameraMetadata_getConstEntry(a, ACAMERA_LENS_INFO_AVAILABLE_FOCAL_LENGTHS, &fa) != ACAMERA_OK ||
        ACameraMetadata_getConstEntry(b, ACAMERA_LENS_INFO_AVAILABLE_FOCAL_LENGTHS, &fb) != ACAMERA_OK ||
        fa.count < 1 || fb.count < 1)
        return false;
    return std::abs(fa.data.f[0] - fb.data.f[0]) <= 0.01f * std::max(fa.data.f[0], fb.data.f[0]);
}
}  // namespace
CameraDeviceSession::CameraDeviceSession() {
    manager_ = ACameraManager_create();
    if (!manager_) throw std::runtime_error("ACameraManager_create failed");
}
CameraDeviceSession::~CameraDeviceSession() {
    releaseHeldGate();
    releaseCharacteristics();
    if (manager_) ACameraManager_delete(manager_);
}
void CameraDeviceSession::releaseRequestOutputs(bool orphan) noexcept {
    if (orphan) {
        // The orphaned session may still write to the companion and capture windows and use its outputs.
        (void)request_.release();
        (void)sessionParameters_.release();
        (void)closedSession_.release();
        captureWindow_ = nullptr;
        captureConfigured_ = false;
        {
            // The orphaned reader keeps streaming into nothing; the frame the sink holds stays valid with it.
            std::lock_guard<std::mutex> lock(companionSinkMutex_);
            companionViewfinderReader_ = nullptr;
        }
        companionReader_ = nullptr;
        companionWindow_ = nullptr;
        companionTargeted_ = false;
        companionFromProfile_ = false;
        auxJpegReader_ = nullptr;
        auxJpegConfigured_ = false;
        return;
    }
    request_.reset();
    sessionParameters_.reset();
    closedSession_.reset();
    captureWindow_ = nullptr;
    captureConfigured_ = false;
    stillKeys_.clear();
    companionWindow_ = nullptr;
    companionTargeted_ = false;
    retireCompanionViewfinder();
    if (companionReader_) AImageReader_delete(companionReader_);
    companionReader_ = nullptr;
    companionFromProfile_ = false;
    auxJpegConfigured_ = false;
    if (auxJpegReader_) AImageReader_delete(auxJpegReader_);
    auxJpegReader_ = nullptr;
}
void CameraDeviceSession::releaseCharacteristics() noexcept {
    if (characteristics_) ACameraMetadata_free(characteristics_);
    characteristics_ = nullptr;
    vendorTags_.clear();
}
std::optional<int64_t> CameraDeviceSession::vendorResultValue(const ACameraMetadata* result, const std::string& name) {
    if (!result || !characteristics_ || !cameraContext_) return std::nullopt;
    auto it = vendorTags_.find(name);
    if (it == vendorTags_.end())
        it = vendorTags_.emplace(name, resolveMetadataTagByNameCompat(characteristics_, cameraContext_->cameraId.c_str(),
                                                                      name.c_str(), nullptr)).first;
    if (!it->second) return std::nullopt;
    ACameraMetadata_const_entry e{};
    if (ACameraMetadata_getConstEntry(result, *it->second, &e) != ACAMERA_OK || e.count == 0) return std::nullopt;
    switch (e.type) {
        case ACAMERA_TYPE_BYTE: return e.data.u8[0];
        case ACAMERA_TYPE_INT32: return e.data.i32[0];
        case ACAMERA_TYPE_INT64: return e.data.i64[0];
        default: return std::nullopt;
    }
}
void CameraDeviceSession::logKeyResultsOnce(const ACameraMetadata* result, const Diagnostic& diag) {
    if (!resultKeysPending_ || !result) return;
    resultKeysPending_ = false;
    logKeyResults(result, characteristics_, resultKeys_, resultKeysCameraId_.c_str(), resultKeysLensId_, diag);
}
void CameraDeviceSession::releaseHeldGate() noexcept {
    if (heldGate_.empty()) return;
    releaseVendorCameraGate(heldGate_);
    heldGate_.clear();
}
void CameraDeviceSession::closeDeviceDetached(std::function<void()> afterClose) {
    std::unique_ptr<CameraDeviceDriver> closing = std::move(device_);
    {
        std::lock_guard<std::mutex> lock(gPendingCloseMutex);
        ++gPendingCloses;
    }
    std::thread([closing = std::move(closing), afterClose = std::move(afterClose)]() mutable {
        if (closing) closing->close();
        closing.reset();
        if (afterClose) afterClose();
        {
            std::lock_guard<std::mutex> lock(gPendingCloseMutex);
            --gPendingCloses;
        }
        gPendingCloseCv.notify_all();
    }).detach();
}

std::optional<LensRoute> CameraDeviceSession::select(const LensRoute& requested, const Diagnostic& diag) {
    ++generation_;
    emitCameraDiscovery(manager_, diag);
    ACameraMetadata* chars = nullptr;
    const camera_status_t cs = ACameraManager_getCameraCharacteristics(manager_, requested.cameraId.c_str(), &chars);
    if (!ok(cs) || !chars) {
        diag("CAMERA_NDK_SELECTION_REJECT cameraId=" + requested.cameraId +
             " stage=characteristics status=" + statusText(cs));
        return std::nullopt;
    }

    // A physical sub-camera streams through its logical parent: the device,
    // controls and vendor keys stay on the logical camera, while the RAW
    // stream sizes and sensor/color metadata come from the physical camera.
    ACameraMetadata* sensorChars = chars;
    if (!requested.physicalCameraId.empty()) {
        sensorChars = nullptr;
        const camera_status_t ps = ACameraManager_getCameraCharacteristics(
            manager_, requested.physicalCameraId.c_str(), &sensorChars);
        if (!ok(ps) || !sensorChars) {
            ACameraMetadata_free(chars);
            diag("CAMERA_NDK_SELECTION_REJECT cameraId=" + requested.cameraId +
                 " physicalCameraId=" + requested.physicalCameraId + " stage=physical_characteristics status=" +
                 statusText(ps));
            return std::nullopt;
        }
    }
    const auto releaseSensorChars = [&] {
        if (sensorChars != chars) ACameraMetadata_free(sensorChars);
        sensorChars = nullptr;
    };

    lensOis_ = false;
    if (ACameraMetadata_const_entry e{};
        ACameraMetadata_getConstEntry(sensorChars, ACAMERA_LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION, &e) == ACAMERA_OK &&
        e.data.u8) {
        for (uint32_t i = 0; i < e.count; ++i)
            if (e.data.u8[i] == ACAMERA_LENS_OPTICAL_STABILIZATION_MODE_ON) lensOis_ = true;
    }
    rawStreams_ = rawOutputStreams(sensorChars);
    // An unlisted (vendor full-size) stream is configured as the profile says; the HAL decides at configure time.
    const auto negotiated =
        requested.highResLive && requested.preferredStream.width && requested.preferredStream.height
            ? std::optional<geometry::RawStreamOption>(geometry::RawStreamOption{requested.preferredStream.format,
                                                                                requested.preferredStream.width,
                                                                                requested.preferredStream.height})
            : geometry::negotiateRawStream(rawStreams_, requested.preferredStream);
    if (!negotiated) {
        releaseSensorChars();
        ACameraMetadata_free(chars);
        diag("CAMERA_NDK_SELECTION_REJECT cameraId=" + requested.cameraId + " stage=raw_stream reason=no_usable_raw");
        return std::nullopt;
    }
    LensRoute route = requested;
    route.stream = *negotiated;
    {
        const auto& p = requested.preferredStream;
        std::ostringstream line;
        line << "CAMERA_NDK_RAW_STREAM_NEGOTIATED cameraId=" << route.cameraId
             << " physicalCameraId=" << (route.physicalCameraId.empty() ? "none" : route.physicalCameraId)
             << " lensId=" << route.lensId
             << " requested=" << geometry::rawPixelFormatName(p.format) << ':' << p.width << 'x' << p.height
             << " selected=" << geometry::rawPixelFormatName(route.stream.format) << ':' << route.stream.width << 'x'
             << route.stream.height;
        diag(line.str());
    }

    std::string metadataError;
    auto parsed = metadata::readCameraContextMetadata(sensorChars, route.cameraId, route.lensId, generation_,
                                                      route.stream.width, route.stream.height, &metadataError);
    releaseSensorChars();
    if (!parsed) {
        ACameraMetadata_free(chars);

        diag("CAMERA_NDK_SELECTION_REJECT cameraId=" + route.cameraId + " stage=metadata error=" + metadataError);
        return std::nullopt;
    }
    parsed->rawFormat = route.stream.format;
    parsed->rawReaderUsage = route.rawBufferUsage;
    parsed->rawBufferCount = route.rawBufferCount;
    parsed->rawBufferTestFirst = route.rawBufferTestFirst;
    parsed->rawBufferFallBack = route.rawBufferFallBack;
    parsed->photoBufferUsage = route.photoBufferUsage;
    parsed->photoBufferCount = route.photoBufferCount;
    parsed->guardStillExposure = requiresStillExposureGuard(route);
    parsed->cfaBlock = route.sensorLayoutBlock;
    parsed->rawPackedBits = route.rawPackedBits;
    parsed->photoCfaBlock = route.photoSensorLayoutBlock;
    parsed->cfaLiveQuality = route.liveRemosaic;
    parsed->cfaPhotoQuality = route.photoRemosaic;
    parsed->profileDistortion = route.distortion;
    parsed->profileMirror = route.mirror;
    if (route.inSensorZoom > 1.0f) {
        parsed->inSensorZoom = route.inSensorZoom;
        for (float& side : parsed->sensorPhysicalSizeMm) side /= route.inSensorZoom;
    }
    if (const int repaired = color::repairPlaceholderForwardMatrices(parsed->color); repaired > 0)
        diag("CAMERA_FORWARD_MATRIX_PLACEHOLDER cameraId=" + route.cameraId + " lens=" + route.lensId +
             " replaced=" + std::to_string(repaired) + " source=color_matrix");
    // A logical camera can publish no camera colour at all (OPPO Find X9 Ultra 1x: the ColorMatrix is sRGB with
    // white balance baked in), while the physical camera behind it has the real calibration. Borrow that.
    if (route.physicalCameraId.empty() && color::hasPlaceholderForwardMatrix(parsed->color)) {
        bool borrowed = false;
        for (const auto& id : sensorSiblingIds(manager_, chars, route.cameraId)) {
            ACameraMetadata* donorChars = nullptr;
            if (!ok(ACameraManager_getCameraCharacteristics(manager_, id.c_str(), &donorChars)) || !donorChars) continue;
            std::string donorError;
            std::optional<metadata::CameraContextMetadata> donor;
            if (sameSensor(chars, donorChars))
                donor = metadata::readCameraContextMetadata(donorChars, id, route.lensId, generation_, route.stream.width,
                                                            route.stream.height, &donorError);
            ACameraMetadata_free(donorChars);
            if (!donor) continue;
            color::repairPlaceholderForwardMatrices(donor->color);
            if (color::hasPlaceholderForwardMatrix(donor->color)) continue;
            parsed->color = donor->color;
            diag("CAMERA_COLOR_BORROWED cameraId=" + route.cameraId + " lens=" + route.lensId + " from=" + id +
                 " reason=placeholder_forward_matrix");
            borrowed = true;
            break;
        }
        // No real calibration for this sensor anywhere (vivo V2562 and OPPO PKJ110 front cameras: ColorMatrix and
        // ForwardMatrix are all sRGB placeholders, and the ISP's per-frame matrix is identity). Camera RGB shown
        // as sRGB is visibly dull, so use the phone's main back camera calibration as a generic one. Its
        // CameraCalibration is that unit's own sensor trim, so it is reset to identity.
        if (!borrowed) {
            ACameraIdList* list = nullptr;
            if (ACameraManager_getCameraIdList(manager_, &list) == ACAMERA_OK && list) {
                for (int i = 0; i < list->numCameras && !borrowed; ++i) {
                    const std::string id = list->cameraIds[i];
                    if (id == route.cameraId) continue;
                    ACameraMetadata* donorChars = nullptr;
                    if (!ok(ACameraManager_getCameraCharacteristics(manager_, id.c_str(), &donorChars)) || !donorChars)
                        continue;
                    std::string donorError;
                    auto donor = metadata::readCameraContextMetadata(donorChars, id, route.lensId, generation_,
                                                                     route.stream.width, route.stream.height,
                                                                     &donorError);
                    ACameraMetadata_free(donorChars);
                    if (!donor || donor->lensFacing != ACAMERA_LENS_FACING_BACK) continue;
                    color::repairPlaceholderForwardMatrices(donor->color);
                    if (color::hasPlaceholderForwardMatrix(donor->color) || !donor->color.forwardMatrix1.valid)
                        continue;
                    metadata::Matrix3x3 identity{};   // rowMajor defaults to identity
                    identity.valid = true;
                    donor->color.calibrationTransform1 = identity;
                    donor->color.calibrationTransform2 = identity;
                    parsed->color = donor->color;
                    diag("CAMERA_COLOR_BORROWED cameraId=" + route.cameraId + " lens=" + route.lensId + " from=" + id +
                         " reason=generic_main_camera");
                    borrowed = true;
                }
                ACameraManager_deleteCameraIdList(list);
            }
        }
        if (!borrowed)
            diag("CAMERA_COLOR_PLACEHOLDER_UNRESOLVED cameraId=" + route.cameraId + " lens=" + route.lensId);
    }
    cameraColour_ = parsed->color;
    applyColour(*parsed, route, diag);
    if (route.colourOrder && int32_t(*route.colourOrder) != parsed->camera2Cfa) {
        // The black pattern is per sensor position: undo the reported order, apply the profile's.
        const auto pattern = geometry::reorderRggbByCode(parsed->baselineBlackLevelPhysicalRggb, parsed->camera2Cfa);
        parsed->baselineBlackLevelPhysicalRggb = geometry::reorderRggbByCode(pattern, *route.colourOrder);
        parsed->camera2Cfa = int32_t(*route.colourOrder);
        parsed->rawPreviewCfa = *route.colourOrder;
    }
    if (route.sensorLayoutBlock > 1 || route.colourOrder)
        diag("CAMERA_CFA_OVERRIDE lens=" + route.lensId + " block=" + std::to_string(route.sensorLayoutBlock) +
             " order=" + std::to_string(parsed->rawPreviewCfa) + " live=" + std::to_string(route.liveRemosaic) +
             " photo=" + std::to_string(route.photoRemosaic));

    cameraContext_ = std::make_shared<const metadata::CameraContextMetadata>(std::move(*parsed));
    characteristics_ = chars;
    diag(std::string("CAMERA_ZSL_PROBE enableZslInSessionKeys=") +
         (containsI32Tag(chars, ACAMERA_REQUEST_AVAILABLE_SESSION_KEYS, ACAMERA_CONTROL_ENABLE_ZSL) ? "true"
                                                                                                          : "false") +
         " repeatingIntent=PREVIEW enableZslRequest=false");

    return route;
}
CameraControlState CameraDeviceSession::initialControls(const LensRoute& route) const {
    auto state = readInitialCameraControlState(characteristics_, route, generation_);
    state.capabilities.lensOis = state.capabilities.oisSupported && lensOis_;
    return state;
}
bool CameraDeviceSession::open(const LensRoute& route, CameraCallbacks& callbacks, const Diagnostic& diag,
                               std::unique_lock<std::mutex>& controllerLock,
                               const std::function<bool()>& stillCurrent) {
    const auto deadline = std::chrono::steady_clock::now() + kOpenBudget;
    {
        std::unique_lock<std::mutex> lock(gPendingCloseMutex);
        if (gPendingCloses > 0) {
            diag("CAMERA_NDK_OPEN_WAIT_CLOSE pending=" + std::to_string(gPendingCloses) +
                 " cameraId=" + route.cameraId);
            // Device close drains callbacks that also need the controller lock.
            controllerLock.unlock();
            gPendingCloseCv.wait_until(lock, deadline, [] { return gPendingCloses == 0; });
            // Never reacquire the controller lock while holding the close lock:
            // a concurrent teardown takes them in the opposite order.
            lock.unlock();
            controllerLock.lock();
        }
    }

    // Vendor state the route needs while open; released when the device has closed.
    if (!route.vendorGate.empty() && heldGate_ != route.vendorGate) {
        releaseHeldGate();
        std::string gateError;
        if (!acquireVendorCameraGate(route.vendorGate, &gateError)) {
            diag("CAMERA_NDK_VENDOR_GATE_REFUSED gate=" + route.vendorGate + " cameraId=" + route.cameraId +
                 " reason=" + gateError);
            return false;
        }
        heldGate_ = route.vendorGate;
        diag("CAMERA_NDK_VENDOR_GATE_ACQUIRED gate=" + route.vendorGate + " cameraId=" + route.cameraId +
             " " + describeVendorCameraGate(route.vendorGate));
    }

    const bool java = effectiveCameraApi(route) == CameraApi::Java;
    auto backoff = kOpenRetryInitial;
    for (int attempt = 1;; ++attempt) {
        if (!stillCurrent()) return false;
        auto* deviceContext = callbacks.deviceContext(generation_);
        deviceContext_ = deviceContext;
        int os = ACAMERA_OK;
        if (java) {
            std::string error;
            device_ = openJavaCamera(route.cameraId, deviceContext, &os, &error);
            if (!device_) diag("CAMERA_JAVA_OPEN_FAILURE cameraId=" + route.cameraId + " status=" + statusText(os) +
                               " reason=" + error);
        } else {
            auto state = CameraCallbacks::deviceState(deviceContext);
            ACameraDevice* device = nullptr;
            os = ACameraManager_openCamera(manager_, route.cameraId.c_str(), &state, &device);
            if (ok(os) && device) device_ = std::make_unique<NdkDeviceDriver>(device);
        }
        if (ok(os) && device_) {
            if (java) diag("CAMERA_API lens=" + route.lensId + " cameraApi=java available=1");
            if (attempt > 1) {
                diag("CAMERA_NDK_OPEN_RECOVERED cameraId=" + route.cameraId + " attempts=" + std::to_string(attempt));
            }
            return true;
        }
        // A failed open has no live device that can retain the context.
        delete deviceContext_;
        deviceContext_ = nullptr;
        diag("CAMERA_NDK_OPEN_FAILURE cameraId=" + route.cameraId + " status=" + statusText(os) +
             " attempt=" + std::to_string(attempt));

        // The HAL can keep reporting the previous camera as in use for a moment after its close returns.
        // ACameraManager can also briefly drop the id after a close ("Camera ID 0 does not exist!",
        // reported as ACAMERA_ERROR_UNKNOWN) until the service re-announces it; Samsung hits this
        // on most lens switches, and without a retry the watchdog restarts the camera 8 s later.
        const bool busy = os == ACAMERA_ERROR_MAX_CAMERA_IN_USE || os == ACAMERA_ERROR_CAMERA_IN_USE ||
                          os == ACAMERA_ERROR_UNKNOWN;
        if (!busy || std::chrono::steady_clock::now() + backoff >= deadline) {
            releaseHeldGate();
            return false;
        }
        controllerLock.unlock();
        std::this_thread::sleep_for(backoff);
        controllerLock.lock();
        backoff = std::min(backoff * 2, kOpenRetryMax);
    }
}
void CameraDeviceSession::retireCompanionViewfinder() noexcept {
    std::lock_guard<std::mutex> lock(companionSinkMutex_);
    if (!companionViewfinderReader_) return;
    companionViewfinderReader_ = nullptr;
    // The sink deletes the AImage it holds before its reader goes.
    if (companionReleased_) companionReleased_();
}
bool CameraDeviceSession::addCompanionStream(const std::string& physicalCameraId,
                                             uint32_t rawWidth, uint32_t rawHeight,
                                             const CompanionRecipe& companion, int64_t streamUseCase,
                                             std::vector<SessionOutput>& outputs, const Diagnostic& diag) {
    const auto& profileSize = companion.size;
    const bool privateFormat = companion.privateFormat;
    CompanionSizeChoice size;
    if (profileSize) {
        size = {int32_t(profileSize->first), int32_t(profileSize->second)};
        size.sameShape = sameAspect(size.width, size.height, int32_t(rawWidth), int32_t(rawHeight));
    } else {
        // A physical output must use a size the physical camera advertises; the
        // logical camera's list can differ and the HAL rejects the configure.
        ACameraMetadata* sizeChars = characteristics_;
        if (!physicalCameraId.empty() &&
            !ok(ACameraManager_getCameraCharacteristics(manager_, physicalCameraId.c_str(), &sizeChars)))
            sizeChars = nullptr;
        if (sizeChars)
            size = pickCompanionSize(yuvOutputSizes(sizeChars), int32_t(rawWidth), int32_t(rawHeight), companion.fallback);
        if (sizeChars && sizeChars != characteristics_) ACameraMetadata_free(sizeChars);
    }
    const int32_t width = size.width, height = size.height;
    const auto fail = [&](const std::string& stage, int status) {
        diag("CAMERA_COMPANION_STREAM size=" + std::to_string(width) + "x" + std::to_string(height) +
             " stage=" + stage + " status=" + std::to_string(status) + " fallback=raw_only");
        return false;
    };
    if (width <= 0 || height <= 0) return fail("size", 0);
    // The probe viewfinder holds up to two frames while the GPU draws them; the reader needs room to keep streaming.
    const int32_t maxImages = probe50_ ? std::max<int32_t>(int32_t(companion.maxImages), 5) : int32_t(companion.maxImages);
    // The defaults reproduce the old readers: PRIVATE samples on the GPU, YUV keeps the reader's own usage.
    const media_status_t ms =
        companion.usage ? AImageReader_newWithUsage(width, height, privateFormat ? AIMAGE_FORMAT_PRIVATE : AIMAGE_FORMAT_YUV_420_888,
                                                    *companion.usage, maxImages, &companionReader_)
        : privateFormat ? AImageReader_newWithUsage(width, height, AIMAGE_FORMAT_PRIVATE,
                                                    AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE, maxImages, &companionReader_)
                        : AImageReader_new(width, height, AIMAGE_FORMAT_YUV_420_888, maxImages, &companionReader_);
    if (ms != AMEDIA_OK || !companionReader_) return fail("reader", ms);
    // Frames exist only to keep the HAL streaming and are dropped on arrival, except in the 3x 50 MP probe layout,
    // where they are the viewfinder: the newest one goes to the sink.
    AImageReader_ImageListener listener{};
    listener.context = &companionListener_;
    listener.onImageAvailable = [](void* context, AImageReader* reader) {
        auto* self = static_cast<CompanionListener*>(context)->owner;
        std::lock_guard<std::mutex> lock(self->companionSinkMutex_);
        if (self->companionSink_ && reader == self->companionViewfinderReader_) {
            AImage* latest = nullptr;
            if (AImageReader_acquireLatestImage(reader, &latest) == AMEDIA_OK && latest) self->companionSink_(latest);
            return;
        }
        AImage* image = nullptr;
        while (AImageReader_acquireNextImage(reader, &image) == AMEDIA_OK && image) {
            AImage_delete(image);
            image = nullptr;
        }
    };
    if (const auto ls = AImageReader_setImageListener(companionReader_, &listener); ls != AMEDIA_OK)
        return fail("listener", ls);
    ANativeWindow* window = nullptr;
    if (const auto ws = AImageReader_getWindow(companionReader_, &window); ws != AMEDIA_OK || !window)
        return fail("window", ws);
    outputs.push_back({window, physicalCameraId, streamUseCase});
    companionWindow_ = window;
    if (probe50_) {
        std::lock_guard<std::mutex> lock(companionSinkMutex_);
        companionViewfinderReader_ = companionReader_;
    }
    companionFromProfile_ = profileSize.has_value();
    companionDetachable_ = companion.detach;
    std::string tuning = ":images=" + std::to_string(maxImages) + ":detach=" + (companion.detach ? "1" : "0");
    if (companion.usage) {
        char usageText[24];
        std::snprintf(usageText, sizeof(usageText), "0x%llx", static_cast<unsigned long long>(*companion.usage));
        tuning += std::string(":usage=") + usageText;
    }
    if (companion.physical) tuning += *companion.physical ? ":physical=1" : ":physical=0";
    if (companion.fallback != CompanionFallback::Base)
        tuning += companion.fallback == CompanionFallback::Nearest ? ":fallback=nearest" : ":fallback=none";
    companionFacts_ = SessionRecipeFacts::Companion{privateFormat ? "PRIVATE" : "YUV_420_888", width, height, true,
                                                    profileSize ? "profile" : "automatic",
                                                    size.sameShape ? "raw" : "fallback", tuning};
    diag("CAMERA_COMPANION_STREAM size=" + std::to_string(width) + "x" + std::to_string(height) +
         std::string(privateFormat ? " format=PRIVATE" : " format=YUV_420_888") + " status=0 source=" + std::string(profileSize ? "profile" : "automatic") +
         " shape=" + (size.sameShape ? "raw" : "fallback"));
    return true;
}
bool CameraDeviceSession::addAuxJpegStream(const std::pair<uint32_t, uint32_t>& size, std::optional<uint64_t> usage,
                                           int64_t streamUseCase, std::vector<SessionOutput>& outputs,
                                           const Diagnostic& diag) {
    const auto fail = [&](const std::string& stage, int status) {
        diag("CAMERA_AUX_JPEG_STREAM size=" + std::to_string(size.first) + "x" + std::to_string(size.second) +
             " stage=" + stage + " status=" + std::to_string(status));
        return false;
    };
    const media_status_t ms =
        usage ? AImageReader_newWithUsage(int32_t(size.first), int32_t(size.second), AIMAGE_FORMAT_JPEG, *usage, 2,
                                          &auxJpegReader_)
              : AImageReader_new(int32_t(size.first), int32_t(size.second), AIMAGE_FORMAT_JPEG, 2, &auxJpegReader_);
    if (ms != AMEDIA_OK || !auxJpegReader_) return fail("reader", ms);
    // No request targets it; drop anything the HAL still writes.
    AImageReader_ImageListener listener{};
    listener.onImageAvailable = [](void*, AImageReader* reader) {
        AImage* image = nullptr;
        while (AImageReader_acquireNextImage(reader, &image) == AMEDIA_OK && image) {
            AImage_delete(image);
            image = nullptr;
        }
    };
    if (const auto ls = AImageReader_setImageListener(auxJpegReader_, &listener); ls != AMEDIA_OK)
        return fail("listener", ls);
    ANativeWindow* window = nullptr;
    if (const auto ws = AImageReader_getWindow(auxJpegReader_, &window); ws != AMEDIA_OK || !window)
        return fail("window", ws);
    outputs.push_back({window, std::string(), streamUseCase});
    auxJpegConfigured_ = true;
    diag("CAMERA_AUX_JPEG_STREAM size=" + std::to_string(size.first) + "x" + std::to_string(size.second) +
         " status=0 targeted=0");
    return true;
}
bool CameraDeviceSession::updateRequestKeys(const std::vector<CameraKeySetting>& keys, const std::string& cameraId,
                                            const Diagnostic& diag) {
    if (!request_ || !session_) return false;
    const auto applied = applyCameraKeySettings(request_.get(), characteristics_, keys, cameraId.c_str(),
                                                CameraKeySetting::Scope::Request, "lens_live", diag);
    if (!applied.failures.empty()) return false;
    if (captureWindow_) {  // a capture stream's stills carry the lens keys themselves
        stillKeys_ = keys;
        stillKeysCameraId_ = cameraId;
    }
    resultKeys_ = keys;
    resultKeysCameraId_ = cameraId;
    resultKeysPending_ = !resultKeys_.empty();
    return true;
}

void CameraDeviceSession::applyColour(metadata::CameraContextMetadata& context, const LensRoute& route,
                                      const Diagnostic& diag) const {
    context.color = cameraColour_;
    context.dcpProfile = nullptr;
    if (route.dcp) {
        if (auto calibration = color::dcpColorCalibration(*route.dcp)) {
            context.color = *calibration;
            context.dcpProfile = route.dcp;
            diag("DCP_PROFILE_APPLY lens=" + route.lensId + " " + color::describe(*route.dcp));
        }
    } else if (!route.dcpPath.empty()) {
        diag("DCP_PROFILE_SKIP lens=" + route.lensId + " error=" + route.dcpError);
    }
}

void CameraDeviceSession::updateColour(const LensRoute& route, const Diagnostic& diag) {
    if (!cameraContext_) return;
    auto next = std::make_shared<metadata::CameraContextMetadata>(*cameraContext_);
    applyColour(*next, route, diag);
    cameraContext_ = std::move(next);
}

bool CameraDeviceSession::detachCompanionTarget(const Diagnostic& diag) {
    if (!companionDetachable_ || !companionTargeted_ || !request_ || !companionWindow_) return false;
    const RequestStatus s = request_->removeTarget(companionWindow_);
    diag("CAMERA_COMPANION_TARGET_DETACHED status=" + statusText(s));
    if (!ok(s)) return false;
    companionTargeted_ = false;
    return true;
}
SessionRecipeFacts CameraDeviceSession::recipeFacts(const std::optional<LensRoute>& selected,
                                                    const SessionRecipe& recipe,
                                                    RequestTemplate repeatingTemplate) const {
    SessionRecipeFacts f;
    f.stillStrategy = stillStrategyName(recipe.still);
    f.gateHold = gateHoldName(recipe.gateHold);
    f.sessionParams = sessionParamsName(recipe.sessionParams);
    f.requestDefaults = requestDefaultsName(recipe.requestDefaults);
    f.cameraApi = backendName();
    f.opMode = recipe.opMode;
    f.rawUseCase = recipe.rawStreamUseCase;
    f.photoUseCase = recipe.photoStreamUseCase;
    f.companionUseCase = recipe.companionStreamUseCase;
    f.auxJpegUseCase = recipe.auxJpegStreamUseCase;
    f.requestTemplate = repeatingTemplate == RequestTemplate::StillCapture ? "still" : "preview";
    f.fpsRange = "none";
    if (RequestEntry e{};
        sessionParameters_ && sessionParameters_->get(ACAMERA_CONTROL_AE_TARGET_FPS_RANGE, &e) == ACAMERA_OK &&
        e.count >= 2 && e.data.i32)
        f.fpsRange = std::to_string(e.data.i32[0]) + ".." + std::to_string(e.data.i32[1]);
    if (companionFacts_) {
        f.companion = *companionFacts_;
        f.companion->targeted = companionWindow_ && companionTargeted_;
    }
    if (!selected) return f;
    f.lensId = selected->lensId;
    f.cameraId = selected->cameraId;
    f.physicalCameraId = selected->physicalCameraId;
    f.rawFormat = geometry::rawPixelFormatName(selected->stream.format);
    f.rawWidth = selected->stream.width;
    f.rawHeight = selected->stream.height;
    for (const auto& key : selected->vendorKeys) {
        if (!key.enabled) continue;
        switch (key.scope) {
            case CameraKeySetting::Scope::Session: ++f.sessionKeys; break;
            case CameraKeySetting::Scope::Request: ++f.requestKeys; break;
            case CameraKeySetting::Scope::Still: ++f.stillKeys; break;
            case CameraKeySetting::Scope::Decision: ++f.decisionKeys; break;
            case CameraKeySetting::Scope::SessionAndRequest: ++f.sessionKeys; ++f.requestKeys; break;
        }
    }
    if (auxJpegConfigured_ && selected->auxJpegSize) f.auxJpeg = selected->auxJpegSize;
    if (captureConfigured_ && selected->photoStream)
        f.photoStream = std::make_pair(selected->photoStream->width, selected->photoStream->height);
    f.rawBufferUsage = selected->rawBufferUsage;
    f.photoBufferUsage = selected->photoBufferUsage;
    f.startupDelayMs = selected->startupDelayMs;
    f.frameRate = selected->frameRate;
    f.vendorGate = selected->vendorGate;
    f.stopViewfinderForPhotos = selected->stopViewfinderForPhotos;
    return f;
}
bool CameraDeviceSession::createSession(ANativeWindow* window, const std::optional<LensRoute>& selected,
                                        const SessionRecipe& recipe, const CameraControlState& control,
                                        const CameraMeteringRequest& metering, CameraCallbacks& callbacks,
                                        CameraRequestPipeline& pipeline, const Diagnostic& diag,
                                        const std::function<bool(int32_t)>& waitForStartup) {
    rawWindow_ = window;
    companionFacts_.reset();
    companionDetachable_ = false;
    stillGate_ = recipe.gate;

    if (!device_ || !rawWindow_) {
        return false;
    }

    auto fail = [&](const std::string& stage, const std::string& detail) -> bool {
        diag("CAMERA_NDK_SESSION_FAILURE stage=" + stage + " " + detail);

        return false;
    };

    RequestStatus s = ACAMERA_OK;
    const std::string physicalCameraId = selected ? selected->physicalCameraId : std::string();
    std::vector<SessionOutput> outputs;
    {
        char value[PROP_VALUE_MAX] = {};
        // The lens's companionViewfinder flag, or (testing) debug.rawr.probe50 1 / 2 on any lens with a photo stream.
        const bool profile = selected && selected->companionViewfinder;
        const bool set = !profile && __system_property_get("debug.rawr.probe50", value) > 0;
        probe50_ = captureWindow_ && (profile || (set && (value[0] == '1' || value[0] == '2')));
        probe50RawOnlyStill_ = probe50_ && (profile || value[0] == '2');
    }
    shotHandover().setCompanionCarry(probe50_);
    if (probe50_) diag(std::string("COMPANION_WB_CARRY carried=") + (shotHandover().carried() ? "yes" : "none"));
    if (!probe50_) outputs.push_back({rawWindow_, physicalCameraId, recipe.rawStreamUseCase});
    const uint32_t rawWidth = selected ? selected->stream.width : 0, rawHeight = selected ? selected->stream.height : 0;
    profileCompanionTargeted_ = !selected || selected->companionTargeted;
    stopViewfinderForPhotos_ = selected && selected->stopViewfinderForPhotos;
    captureStillTemplate_ = recipe.captureStillTemplate;
    photoIncludePreview_ = recipe.photoIncludePreview && !probe50_;
    const bool companionStream = recipe.companion.has_value();
    const auto companionSize = recipe.companion ? recipe.companion->size : std::nullopt;
    // The companion follows the route's physical camera unless the recipe says otherwise.
    const std::string companionPhysicalId =
        companionStream && !recipe.companion->physical.value_or(true) ? std::string() : physicalCameraId;
    if (companionStream && !addCompanionStream(companionPhysicalId, rawWidth, rawHeight, *recipe.companion,
                                               recipe.companionStreamUseCase, outputs, diag)) {
        // The profile's companion is part of its mode: never run without it.
        if (companionSize) return fail("companion", "reason=profile_companion_unavailable");
        // RAW-only still works on most devices; never block the start on it.
        companionWindow_ = nullptr;
        retireCompanionViewfinder();
        if (companionReader_) AImageReader_delete(companionReader_);
        companionReader_ = nullptr;
        companionFacts_.reset();
    }

    if (recipe.auxJpeg) {
        if (!physicalCameraId.empty()) return fail("aux_jpeg", "reason=physical_camera_unsupported");
        if (!addAuxJpegStream(*recipe.auxJpeg, recipe.auxJpegBufferUsage, recipe.auxJpegStreamUseCase, outputs, diag))
            return fail("aux_jpeg", "reason=output");
    }

    if (captureWindow_) {
        // Physical outputs would need the physical camera's sizes; capture routes name a camera directly.
        if (!physicalCameraId.empty()) return fail("capture_output", "reason=physical_camera_unsupported");
        outputs.push_back({captureWindow_, std::string(), recipe.photoStreamUseCase});
        if (selected) {
            stillKeys_ = selected->vendorKeys;
            stillKeysCameraId_ = selected->cameraId;
        }
    }

    auto* callbackContext = callbacks.sessionContext(generation_);
    callbackContext->physicalCameraId = physicalCameraId;
    callbackContext->outputWindows.clear();
    callbackContext->outputLabels.clear();
    for (const auto& o : outputs) {
        callbackContext->outputWindows.push_back(o.window);
        callbackContext->outputLabels.push_back(o.window == rawWindow_         ? "raw"
                                                : o.window == companionWindow_ ? "companion"
                                                : o.window == captureWindow_   ? "capture"
                                                                               : "aux_jpeg");
    }
    sessionContext_ = callbackContext;
    staticLevels_.reset();
    captureStaticLevels_.reset();
    sessionKeysApplied_ = false;

    // Camera2 explicitly recommends supplying a non-template AE target FPS
    // range as a session parameter. Doing this only on the repeating request
    // is too late on some HALs: the session may remain configured around the
    // TEMPLATE_PREVIEW 30/30 assumption and clamp shutter priority near 1/30.
    // Build one session-parameter request, then add the lens profile's
    // session keys (e.g. a vendor sensor/readout mode).
    const RequestTemplate repeatingTemplate =
        recipe.repeatingStillTemplate ? RequestTemplate::StillCapture : RequestTemplate::Preview;
    const bool minimalDefaults = recipe.requestDefaults == RequestDefaults::Minimal;
    const auto joined = [](const std::vector<std::string>& items) {
        std::string out;
        for (const auto& item : items) out += (out.empty() ? "" : ",") + item;
        return out;
    };
    if (recipe.sessionParams != SessionParamsPolicy::None) {
        sessionParameters_ = device_->createRequest(repeatingTemplate, &s);
        if (!ok(s) || !sessionParameters_) {
            return fail("session_request", "status=" + statusText(s));
        }
        s = pipeline.applySessionCadence(sessionParameters_.get(), control);
        if (!ok(s)) {
            return fail("priority_session_fps", "status=" + statusText(s));
        }
        if (recipe.sessionParams == SessionParamsPolicy::Full) {
            // The whole repeating request, built the way the repeating request will be: defaults, the lens's
            // request-scope keys and the control state. The HAL only reads the keys it lists as session keys.
            applyPreviewRequestDefaults(sessionParameters_.get(), *cameraContext_, minimalDefaults);
            if (selected) {
                const auto requestKeys = applyCameraKeySettings(sessionParameters_.get(), characteristics_, selected->vendorKeys,
                                                                selected->cameraId.c_str(),
                                                                CameraKeySetting::Scope::Request, "lens_in_session", diag);
                if (!requestKeys.failures.empty())
                    return fail("lens_request_keys_in_session",
                                "lensId=" + selected->lensId + " failed=" + joined(requestKeys.failures));
            }
            (void)applyCameraControlState(sessionParameters_.get(), control, metering);
        }
    } else if (selected) {
        // Session-scope keys travel in the session parameters; without them the key would be dropped silently.
        for (const auto& key : selected->vendorKeys) {
            if (key.enabled && keyAppliesIn(key.scope, CameraKeySetting::Scope::Session))
                return fail("session_params", "reason=none_conflicts_with_session_key tag=" + key.tag);
        }
    }
    if (selected) {
        // The user configured these keys; a lens that can't get them (e.g. a
        // crop-readout mode) would produce wrong frames, so fail loudly.
        if (sessionParameters_) {
            const auto lensKeys = applyCameraKeySettings(sessionParameters_.get(), characteristics_, selected->vendorKeys,
                                                         selected->cameraId.c_str(), CameraKeySetting::Scope::Session,
                                                         "lens", diag);
            if (!lensKeys.failures.empty())
                return fail("lens_session_keys", "lensId=" + selected->lensId + " failed=" + joined(lensKeys.failures));
            sessionKeysApplied_ = lensKeys.applied > 0;
        }
        staticLevels_ = staticLevelsForStream(*selected, false);
        captureStaticLevels_ = staticLevelsForStream(*selected, true);
    }

    // cameraserver reads the vendor gate (vivo key 40) only while it
    // configures the streams, which this call does synchronously: hold it for
    // the call alone, so a killed process can't leave it set behind a running
    // session. A later session on the same device takes it again.
    if (selected && !selected->vendorGate.empty() && heldGate_.empty()) {
        std::string gateError;
        if (!acquireVendorCameraGate(selected->vendorGate, &gateError))
            return fail("vendor_gate", "gate=" + selected->vendorGate + " reason=" + gateError);
        heldGate_ = selected->vendorGate;
    }
    session_ = device_->createSession(outputs, sessionParameters_.get(), int32_t(recipe.opMode), callbackContext, &s);
    captureConfigured_ = session_ && captureWindow_;
    if (!heldGate_.empty())
        diag("CAMERA_NDK_VENDOR_GATE_STATE gate=" + heldGate_ + " stage=configured session=" + (session_ ? "yes" : "no") +
             " " + describeVendorCameraGate(heldGate_));
    // The recipe says how long the gate is held; capture-stream routes keep it until the device closes
    // (see defaultGateHold).
    if (!heldGate_.empty() && recipe.gateHold == GateHold::UntilConfigured) {
        diag("CAMERA_NDK_VENDOR_GATE_RELEASED gate=" + heldGate_ + " after=configure");
        releaseHeldGate();
    }
    if (!ok(s) || !session_) {
        return fail(sessionKeysApplied_      ? "create_with_session_keys"
                    : sessionParameters_     ? "create_standard_with_session_parameters"
                                             : "create_without_session_parameters",
                    "status=" + statusText(s));
    }

    const std::string lensDescription = "cameraId=" + (selected ? selected->cameraId : std::string("unknown")) +
                                        " lensId=" + (selected ? selected->lensId : std::string("unknown"));
    for (const auto& [streamName, levels] : {std::pair{"viewfinder", staticLevels_},
                                            std::pair{"capture", captureStaticLevels_}}) {
        if (!levels) continue;
        const auto& l = *levels;
        diag("CAMERA_PROFILE_STATIC_LEVELS stream=" + std::string(streamName) + " " + lensDescription +
             " black=" + std::to_string(l.blackRggb[0]) + "," + std::to_string(l.blackRggb[1]) + "," +
             std::to_string(l.blackRggb[2]) + "," + std::to_string(l.blackRggb[3]) +
             " white=" + std::to_string(l.white));
    }

    if (recipe.startupDelayMs > 0) {
        diag("CAMERA_STARTUP_DELAY ms=" + std::to_string(recipe.startupDelayMs));
        if (!waitForStartup(recipe.startupDelayMs)) return false;
    }

    request_ = device_->createRequest(repeatingTemplate, &s);
    if (!ok(s) || !request_) {
        return fail("request", "status=" + statusText(s));
    }

    if (probe50_) {
        // The probe's repeating request is the companion alone: no RAW stream runs continuously.
        if (!companionWindow_ || !profileCompanionTargeted_)
            return fail("probe50", "reason=needs_targeted_companion");
        diag(std::string("PROBE50 active=1 stillRawOnly=") + (probe50RawOnlyStill_ ? "1" : "0") +
             " outputs=companion+capture companion=" +
             (companionFacts_ ? "yes" : "unknown") + " opMode=" + std::to_string(recipe.opMode));
    } else {
        s = request_->addTarget(rawWindow_);
        if (!ok(s)) {
            return fail("add_target", "status=" + statusText(s));
        }
    }
    if (companionWindow_ && profileCompanionTargeted_) {
        s = request_->addTarget(companionWindow_);
        if (!ok(s)) return fail("add_companion_target", "status=" + statusText(s));
        companionTargeted_ = true;
    }

    applyPreviewRequestDefaults(request_.get(), *cameraContext_, minimalDefaults);
    // Stills, multiframe bursts and video all come from this repeating RAW
    // request, so request-scope keys only need to be set here.
    if (selected) {
        const auto lensKeys = applyCameraKeySettings(request_.get(), characteristics_, selected->vendorKeys, selected->cameraId.c_str(),
                                                     CameraKeySetting::Scope::Request, "lens", diag);
        if (!lensKeys.failures.empty())
            return fail("lens_request_keys", "lensId=" + selected->lensId + " failed=" + joined(lensKeys.failures));
        logCarriedKeys(sessionParameters_.get(), request_.get(), characteristics_, selected->vendorKeys, selected->cameraId.c_str(), diag);
        resultKeys_ = selected->vendorKeys;
        resultKeysLensId_ = selected->lensId;
        resultKeysCameraId_ = selected->cameraId;
        resultKeysPending_ = !resultKeys_.empty();
    }
    if (!pipeline.submit(session_.get(), request_.get(), control, metering))
        return fail("initial_repeating", "status=control_or_submit_rejected");
    diag(describeSessionRecipe(recipeFacts(selected, recipe, repeatingTemplate)));
    // Lenses that carry keys or recipe fields: what the HAL was actually sent, for comparing devices and builds.
    if (selected && carriesRecipe(*selected)) {
        dumpCaptureRequest(sessionParameters_.get(), "session_start", diag);
        dumpCaptureRequest(request_.get(), "repeating_start", diag);
    }
    diag("CAMERA_NDK_SESSION_RUNNING companion=" + std::string(companionWindow_ ? "1" : "0") +
         " photoStream=" + (captureConfigured_ ? "1" : "0") + " auxJpeg=" + (auxJpegConfigured_ ? "1" : "0") +
         " template=" + (repeatingTemplate == RequestTemplate::StillCapture ? "still" : "preview"));
    const auto& raw = cameraContext_->geometry;
    diagnostics::RuntimeTraceRecorder::instance().record(
        diagnostics::RuntimeTraceStage::CameraSessionCreated, 0, generation_, -1, 0, 0, companionWindow_ ? 1u : 0u,
        (static_cast<int64_t>(raw.rawBufferWidth) << 32) | static_cast<int64_t>(raw.rawBufferHeight),
        std::atoi(control.capabilities.cameraId.c_str()));
    return true;
}
bool CameraDeviceSession::retire(std::unique_lock<std::mutex>& lock, std::optional<std::chrono::milliseconds> timeout,
                                 const char* diagnosticPrefix, const Diagnostic& diag) {
    if (!session_) return true;

    CameraSessionDriver* const retiringSession = session_.get();
    const uint64_t retiringGeneration = generation_;
    closePending_ = true;
    closeGeneration_ = retiringGeneration;

    const RequestStatus stopStatus = retiringSession->stopRepeating();
    diag(std::string(diagnosticPrefix) + "_RETIRE generation=" + std::to_string(retiringGeneration) +
         " stopRepeatingStatus=" + statusText(stopStatus));

    retiringSession->close();

    const auto closedPredicate = [this, retiringGeneration] {
        return !closePending_ || closeGeneration_ != retiringGeneration;
    };

    bool closed = true;
    if (timeout) {
        closed = closed_.wait_for(lock, *timeout, closedPredicate);
    } else {
        closed_.wait(lock, closedPredicate);
    }
    if (!closed) {
        diag(std::string(diagnosticPrefix) + "_CLOSE_TIMEOUT generation=" + std::to_string(retiringGeneration));
        return false;
    }

    // onClosed owns/deletes its callback context and signals only after its
    // final access to the event sink. Once the predicate is satisfied there can be no
    // late session-state callback dereference through this context.
    if (session_) closedSession_ = std::move(session_);
    sessionContext_ = nullptr;
    diag(std::string(diagnosticPrefix) + "_CLOSED generation=" + std::to_string(retiringGeneration));
    return true;
}
void CameraDeviceSession::forceRetire(const char* diagnosticPrefix, const Diagnostic& diag) {
    if (!session_ && !closePending_) return;
    diag(std::string(diagnosticPrefix) + "_CLOSE_FORCED generation=" + std::to_string(generation_));
    // A session that never reported closed may still call back and write to its outputs: leak it.
    (void)session_.release();
    sessionContext_ = nullptr;
    closePending_ = false;
    closed_.notify_all();
    forcedRetire_ = true;
}
CameraReaderRetirement CameraDeviceSession::release(const Diagnostic& diag) {
    // A live session must be retired before request/output/device state and
    // callback provenance are released.
    if (session_) {
        diag("CAMERA_NDK_TEARDOWN_DEFERRED reason=session_not_retired");
        return {};
    }
    diag("CAMERA_NDK_TEARDOWN_BEGIN hasDevice=" + std::string(device_ ? "true" : "false") +
         " generation=" + std::to_string(generation_));

    ++generation_;
    const bool minimal = forcedRetire_;
    forcedRetire_ = false;
    if (minimal) {
        diag("CAMERA_NDK_TEARDOWN_MINIMAL reason=forced_retire generation=" + std::to_string(generation_));
        rawWindow_ = nullptr;
    }
    releaseRequestOutputs(minimal);
    staticLevels_.reset();
    captureStaticLevels_.reset();
    sessionKeysApplied_ = false;
    if (device_) {
        // ACameraDevice_close() can hang forever on a HAL-wedged device
        // (observed after ERROR_CAMERA_DEVICE with no onClosed: the
        // worker wedged here and every later start queued behind it
        // forever -> black viewfinder with live UI). Close on a detached
        // thread and continue teardown immediately; the orphaned close is
        // bounded to one thread per wedge and the next start reopens the
        // device (retrying via the generation watchdog if the HAL still
        // reports the camera as in use).
        CameraDeviceCallbackContext* const closingContext = deviceContext_;
        deviceContext_ = nullptr;
        diag("CAMERA_NDK_DEVICE_CLOSE_DETACHED generation=" + std::to_string(generation_));
        // The vendor gate goes back only after ACameraDevice_close has returned.
        std::string gate = std::exchange(heldGate_, std::string());
        closeDeviceDetached([closingContext, gate] {
            delete closingContext;
            if (!gate.empty()) releaseVendorCameraGate(gate);
        });
    } else {
        if (deviceContext_) {
            delete deviceContext_;
            deviceContext_ = nullptr;
        }
        releaseHeldGate();
    }
    releaseCharacteristics();
    cameraContext_.reset();
    const auto reader = CameraReaderRetirement{readerGeneration_, !minimal};
    rawWindow_ = nullptr;
    diag("CAMERA_NDK_STOP generation=" + std::to_string(generation_));
    return reader;
}
void CameraDeviceSession::rollbackUnacceptedContext() noexcept {
    if (!session_ && sessionContext_) {
        delete sessionContext_;
        sessionContext_ = nullptr;
    }
}
void CameraDeviceSession::sessionClosed(uint64_t callbackGeneration, const void* closedSession) {
    if (session_ && session_->identity() == closedSession && callbackGeneration == generation_) {
        closedSession_ = std::move(session_);
        sessionContext_ = nullptr;
    }
    if (closePending_ && closeGeneration_ == callbackGeneration) {
        closePending_ = false;
        closed_.notify_all();
    }
}

}  // namespace rawrcam::camera

namespace rawrcam::camera {
bool CameraDeviceSession::hasFullSizeDecision() const noexcept {
    if (!captureConfigured_ || !companionWindow_ || !profileCompanionTargeted_) return false;
    return std::any_of(stillKeys_.begin(), stillKeys_.end(), [](const CameraKeySetting& k) {
        return k.enabled && k.scope == CameraKeySetting::Scope::Decision;
    });
}
bool CameraDeviceSession::repeatFullSizeDecision(CameraRequestPipeline& pipeline, const CameraControlState& control,
                                                 uint64_t tagId, const Diagnostic& diag) {
    if (!session_ || !request_ || !sessionContext_ || !hasFullSizeDecision()) return false;
    // The viewfinder's own shutter keeps the stream cadence; only the gain decides.
    const int64_t exposureNs = control.appliedExposureTimeNs.value_or(33'333'333);
    const int32_t sensitivity = std::max(1, control.capabilities.sensitivityMin);
    return pipeline.repeatBracket(session_.get(), request_.get(), control, {exposureNs, sensitivity}, tagId,
                                  [&](CameraRequest* request) {
        if (request->removeTarget(rawWindow_) != ACAMERA_OK) return false;
        if (!companionTargeted_ && request->addTarget(companionWindow_) != ACAMERA_OK) return false;
        // Long stills also need the widest advertised fps range on these frames
        // (none, or a narrower one, fails the same way).
        const auto& caps = control.capabilities;
        if (caps.priorityAeTargetFpsMin > 0 && caps.priorityAeTargetFpsMax >= caps.priorityAeTargetFpsMin) {
            const int32_t fps[2] = {caps.priorityAeTargetFpsMin, caps.priorityAeTargetFpsMax};
            if (request->setI32(ACAMERA_CONTROL_AE_TARGET_FPS_RANGE, 2, fps) != ACAMERA_OK)
                return false;
        }
        const auto keys = applyCameraKeySettings(request, characteristics_, stillKeys_, stillKeysCameraId_.c_str(),
                                                 CameraKeySetting::Scope::Decision, "lens", diag);
        return keys.applied > 0 && keys.failures.empty();
    });
}
bool CameraDeviceSession::stopRepeating(const Diagnostic& diag) {
    if (!session_) return false;
    const RequestStatus s = session_->stopRepeating();
    diag("CAMERA_REPEATING_STOPPED status=" + statusText(s));
    return ok(s);
}
bool CameraDeviceSession::captureFullSize(CameraRequestPipeline& pipeline, const CameraControlState& control,
                                          const std::vector<CameraRequestPipeline::BracketExposure>& exposures,
                                          uint64_t tagId, const Diagnostic& diag) {
    if (!session_ || !request_ || !captureConfigured_ || !sessionContext_) return false;
    bool keysLogged = false;
    // Per-still ids some vendors need come from the gate's preset (see VendorGatePreset.h).
    int64_t stamp = std::chrono::duration_cast<std::chrono::milliseconds>(
                        std::chrono::system_clock::now().time_since_epoch()).count();
    // Build from the still template, not the repeating request: a copy of the
    // preview request (rawr's statistics / map / region settings) crashes the
    // provider's request metadata handling on these stills.
    RequestStatus created = ACAMERA_OK;
    const auto owned = device_->createRequest(
        captureStillTemplate_ ? RequestTemplate::StillCapture : RequestTemplate::Preview, &created);
    CameraRequest* const base = owned.get();
    if (!ok(created) || !base) return false;
    if (control.capabilities.frameRate > 0 && !ok(pipeline.applySessionCadence(base, control))) return false;
    if (photoIncludePreview_ && !ok(base->addTarget(rawWindow_))) return false;
    // A profile companion rides on every request of its mode, stills included.
    // Probe value 2: the still targets the RAW only (a PRIVATE companion on it lost the RAW buffer, Nov 27).
    if (!probe50RawOnlyStill_ && companionFromProfile_ && profileCompanionTargeted_ && companionWindow_ &&
        !ok(base->addTarget(companionWindow_)))
        return false;
    // A gate's per-still keys exist only on that vendor's cameras; elsewhere their lookup would fail the still.
    const GatePreset& gate = gatePreset(stillGate_);
    const bool gateStillKeys =
        !gate.stillKeys.empty() &&
        resolveMetadataTagByNameCompat(characteristics_, stillKeysCameraId_.c_str(), gate.stillKeys.front().tag.c_str(), nullptr)
            .has_value();
    const auto requestKeys = applyCameraKeySettings(base, characteristics_, stillKeys_, stillKeysCameraId_.c_str(),
                                                    CameraKeySetting::Scope::Request, "lens",
                                                    [](const std::string&) {});
    if (!requestKeys.failures.empty()) return false;
    return pipeline.captureBracket(session_.get(), base, control, exposures, tagId,
                                   [&](CameraRequest* request) {
        if (request->addTarget(captureWindow_) != ACAMERA_OK) return false;
        const uint8_t intent = captureStillTemplate_ ? ACAMERA_CONTROL_CAPTURE_INTENT_STILL_CAPTURE
                                                     : ACAMERA_CONTROL_CAPTURE_INTENT_PREVIEW;
        (void)request->setU8(ACAMERA_CONTROL_CAPTURE_INTENT, 1, &intent);
        // X14U torch (Dec 6, user): the still template has the flash off, so the LED went out for the 50 MP
        // frames and came back with the viewfinder. The torch stays on through them.
        if (control.flashMode == 3) {
            const uint8_t torch = ACAMERA_FLASH_MODE_TORCH;
            const auto status = request->setU8(ACAMERA_FLASH_MODE, 1, &torch);
            if (!ok(status)) diag("CAMERA_STILL_TORCH_FAILED status=" + statusText(status));
        }
        // Keep the preview's OIS mode on the fresh still template: its implicit
        // default can move the optical framing when the full-size mode returns.
        RequestEntry ois{};
        if (request_->get(ACAMERA_LENS_OPTICAL_STABILIZATION_MODE, &ois) == ACAMERA_OK &&
            ois.count == 1 && ois.data.u8) {
            const auto status = request->setU8(ACAMERA_LENS_OPTICAL_STABILIZATION_MODE, 1, ois.data.u8);
            // Optional control: retain the previous template behaviour if this
            // camera rejects it, rather than refusing an otherwise valid photo.
            if (!ok(status)) diag("CAMERA_STILL_OIS_COPY_FAILED status=" + statusText(status));
        }
        // Preserve the actual preview AF mode and retained tap region. Changing
        // AUTO/CONTINUOUS to OFF for one still resets AF and can move the lens.
        // Copy only these focus keys onto the fresh template: cloning the whole
        // preview request is unsafe on this vendor's full-size path.
        RequestEntry af{};
        if (request_->get(ACAMERA_CONTROL_AF_MODE, &af) != ACAMERA_OK || af.count != 1 ||
            !af.data.u8)
            return false;
        uint8_t afMode = af.data.u8[0];
        // Dec 16 test (user: 0.5x 50 MP softer than 12 MP; every 50 MP AF still reports the lens at its closest
        // focus: 0.5x 20 D, 1x 6.67 D, 3x 10 D, whatever the viewfinder had): adb debug.rawr.af_still_hold 1 =
        // an AF still is sent as MF at the viewfinder's distance (stillFocusDistance holds it in AF too).
        if (afMode != ACAMERA_CONTROL_AF_MODE_OFF && control.capabilities.manualFocusSupported &&
            control.stillFocusDistance && std::isfinite(*control.stillFocusDistance) && afStillHold()) {
            afMode = ACAMERA_CONTROL_AF_MODE_OFF;
            if (!keysLogged) diag("CAMERA_AF_STILL_HOLD diopters=" + std::to_string(*control.stillFocusDistance));
        }
        if (request->setU8(ACAMERA_CONTROL_AF_MODE, 1, &afMode) != ACAMERA_OK) return false;
        RequestEntry region{};
        if (request_->get(ACAMERA_CONTROL_AF_REGIONS, &region) == ACAMERA_OK &&
            region.count == 5 && region.data.i32) {
            if (request->setI32(ACAMERA_CONTROL_AF_REGIONS, 5, region.data.i32) != ACAMERA_OK)
                return false;
        }
        // A white balance the viewfinder fixed (Manual WB, or the 12 MP view's gains carried into 3x 50 MP) goes
        // on the still too: the fresh template runs the camera's AWB, which in the 3x 50 MP session never moves
        // from its start gains (yellow indoors, Nov 27). Auto white balance leaves the template as it was.
        RequestEntry awb{};
        if (request_->get(ACAMERA_CONTROL_AWB_MODE, &awb) == ACAMERA_OK && awb.count == 1 && awb.data.u8 &&
            awb.data.u8[0] == ACAMERA_CONTROL_AWB_MODE_OFF) {
            RequestEntry color{}, gains{}, transform{};
            const bool have = request_->get(ACAMERA_COLOR_CORRECTION_GAINS, &gains) == ACAMERA_OK &&
                              gains.count == 4 && gains.data.f &&
                              request_->get(ACAMERA_COLOR_CORRECTION_TRANSFORM, &transform) == ACAMERA_OK &&
                              transform.count == 9 && transform.data.r;
            bool copied = have;
            if (have) {
                const uint8_t colorMode =
                    request_->get(ACAMERA_COLOR_CORRECTION_MODE, &color) == ACAMERA_OK && color.count == 1 &&
                            color.data.u8
                        ? color.data.u8[0]
                        : uint8_t(ACAMERA_COLOR_CORRECTION_MODE_TRANSFORM_MATRIX);
                copied = ok(request->setU8(ACAMERA_CONTROL_AWB_MODE, 1, awb.data.u8)) &&
                         ok(request->setU8(ACAMERA_COLOR_CORRECTION_MODE, 1, &colorMode)) &&
                         ok(request->setFloat(ACAMERA_COLOR_CORRECTION_GAINS, 4, gains.data.f)) &&
                         ok(request->setRational(ACAMERA_COLOR_CORRECTION_TRANSFORM, 9, transform.data.r));
            }
            if (!keysLogged)
                diag(std::string("CAMERA_STILL_WB_COPY ") + (copied ? "ok" : "failed") +
                     (have ? " gains=" + std::to_string(gains.data.f[0]) + "," + std::to_string(gains.data.f[3])
                           : std::string(" missing")));
        }
        // Only the user's MF mode owns a lens-distance request. An AF result's
        // distance is telemetry, not a reason to switch to manual on shutter.
        if (afMode == ACAMERA_CONTROL_AF_MODE_OFF && control.capabilities.manualFocusSupported) {
            if (!control.stillFocusDistance || !std::isfinite(*control.stillFocusDistance)) return false;
            const float distance = *control.stillFocusDistance;
            if (request->setFloat(ACAMERA_LENS_FOCUS_DISTANCE, 1, &distance) != ACAMERA_OK)
                return false;
        }
        auto keys = stillKeys_;
        const double id = double(stamp++);
        if (gateStillKeys)
            for (auto& k : materializeStillKeys(gate.stillKeys, id)) keys.push_back(std::move(k));
        // Log the still keys once per burst.
        const auto result = applyCameraKeySettings(request, characteristics_, keys, stillKeysCameraId_.c_str(),
                                                   CameraKeySetting::Scope::Still, "lens",
                                                   keysLogged ? Diagnostic([](const std::string&) {}) : diag);
        // Every entry the session, the viewfinder and the first still carry
        // (diagnostics: comparing full-size stills with a known-good request).
        if (!keysLogged) {
            diag("CAMERA_STILL_TARGETS raw=" + std::to_string(photoIncludePreview_) +
                 " capture=1 companion=" +
                 std::to_string(!probe50RawOnlyStill_ && companionFromProfile_ && profileCompanionTargeted_ &&
                                companionWindow_));
            dumpCaptureRequest(sessionParameters_.get(), "session", diag);
            dumpCaptureRequest(request_.get(), "repeating", diag);
            dumpCaptureRequest(request, "still", diag);
        }
        keysLogged = true;
        return result.failures.empty();
    });
}
}  // namespace rawrcam::camera
