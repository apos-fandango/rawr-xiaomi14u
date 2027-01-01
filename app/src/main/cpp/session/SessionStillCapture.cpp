#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <thread>

#include "capture/CaptureRequest.h"
#include "capture/BurstLimits.h"
#include "capture/multiframe/MergeExposure.h"
#include "capture/multiframe/QuickPhotos.h"
#include "capture/persistence/CaptureJob.h"
#include "capture/single/RawBufferPool.h"
#include "develop/render/DenoiseProfile.h"
#include "local_tone/ExposureFusion.h"
// Still + multiframe capture routing.
#include "camera/NativeCameraController.h"
#include "diagnostics/logging/NativeLog.h"
#include "session/SessionEngine.h"

namespace rawrcam::session {
uint64_t SessionEngine::recoverStill(const std::string& name, bool multiframe, int dng, int merged, int jpeg) {
    std::lock_guard<std::mutex> lock(mu_);
    try {
        // recover() owns the descriptors from its first statement, including when it throws.
        if (vulkanContext_.device() != VK_NULL_HANDLE && (dng >= 0 || merged >= 0 || jpeg >= 0))
            return capture_.single().recover(name, multiframe, dng, merged, jpeg);
    } catch (const std::exception& e) {
        appendDiagnostic("STILL_RECOVERY_FAILED " + std::string(e.what()));
        return 0;
    }
    for (int fd : {dng, merged, jpeg})
        if (fd >= 0) close(fd);
    return 0;
}

namespace {
constexpr uint64_t kFullSizeUltraPixels = 100'000'000;  // 200 MP stills
// Dec 15 (user): the JPEG's EXIF ISO is the ruler's value when the user set the ISO (I or M), digital gain
// included; marked negative in the request (see JpegCaptureContext::sensitivity). Auto keeps the sensor's report.
void markChosenIso(const rawrcam::camera::NativeCameraController* camera, rawrcam::capture::JpegCaptureRequest& jpeg) {
    if (!camera) return;
    const auto state = camera->controlState();
    using Mode = rawrcam::camera::ExposureControlMode;
    int32_t iso = 0;
    int32_t sensorIso = 0;
    double gainEv = 0.0;
    if (state.exposureMode == Mode::IsoPriority || state.exposureMode == Mode::Manual) {
        iso = state.requestedExtendedSensitivity > 0 ? state.requestedExtendedSensitivity : state.requestedSensitivity;
        if (state.requestedExtendedSensitivity > state.requestedSensitivity && state.requestedSensitivity > 0) {
            sensorIso = state.requestedSensitivity;
            gainEv = std::log2(double(state.requestedExtendedSensitivity) / double(state.requestedSensitivity));
        }
        // Dec 24: the ruler counts in the request scale, which in DCG is 4x the sensor's (request 3200 = sensor 800):
        // EXIF and the note use the sensor's scale.
        const double perRequest = camera->rawrAeContext().reportedPerRequest;
        if (perRequest > 0.0 && std::abs(perRequest - 1.0) > 0.02) {
            iso = int32_t(std::lround(double(iso) * perRequest));
            sensorIso = int32_t(std::lround(double(sensorIso) * perRequest));
        }
    } else if (state.rawrAeRequestIso > 0) {
        // Dec 16 (user: S at 1/320 with the ISO cell at ~11k wrote ISO 3200) / Dec 24: rawr AE's photo ISO is set
        // where the render's AE gain is known: the frame's sensor ISO x that gain (applyRawrAeIso). Not from the
        // request ISO: in DCG the request scale is 4x the sensor's (request 3200 = sensor 800).
        jpeg.output.isoFromRawrAe = true;
        jpeg.output.isoDcg = camera->dcgActive();
    }
    if (iso > 0) jpeg.output.sensitivity = -std::min(iso, 65535);
    // Dec 24 (user): ISO is the photo's (sensor x gain); the UserComment says how it was made.
    if (sensorIso > 0 && gainEv >= 0.05) {
        char ev[16];
        std::snprintf(ev, sizeof ev, "%.1f", gainEv);
        jpeg.output.isoGainNote = "Sensor ISO " + std::to_string(sensorIso) + (camera->dcgActive() ? " (DCG)" : "") +
                                  " + " + ev + " EV digital gain";
    }
}
}  // namespace

uint64_t SessionEngine::requestRawStillCapture(rawrcam::encoding::dng::DngCaptureContext dngContext,
                                               rawrcam::capture::JpegCaptureRequest jpegContext) {
    // Rejections close the destinations as the contexts go out of scope.
    if (!dngContext.outputFd.valid() && !jpegContext.output.outputFd.valid()) {
        appendDiagnostic("RAW_STILL_CAPTURE_REQUEST_REJECTED reason=invalid_dng_fd");
        return 0;
    }
    const bool jpegRequested = jpegContext.output.outputFd.valid();
    if (jpegRequested && (jpegContext.output.quality < 95 || jpegContext.output.quality > 100)) {
        appendDiagnostic("RAW_STILL_CAPTURE_REQUEST_REJECTED reason=invalid_jpeg_quality quality=" +
                         std::to_string(jpegContext.output.quality));
        return 0;
    }
    auto* camera = cameraControls_.controller();
    if (!camera || !camera->stillCaptureMetadataReady()) {
        appendDiagnostic("RAW_STILL_CAPTURE_REQUEST_REJECTED reason=camera_not_streaming");
        return 0;
    }
    const bool fullSize = camera->hasFullSizeCapture();
    // X14U flash (Dec 5): its own fresh frame (precapture + still, or M's single flash); it covers a long M shutter too.
    const bool flash = !fullSize && camera->flashStillArmed();
    // X14U exposure bracket (Dec 13): a set's frame asks for its own exposure (one shot, taken here). Not on the
    // full-size routes or with the flash (the app doesn't offer bracketing there; dropped if it ever arrives).
    auto bracket = camera->takeStillExposureOverride();
    if (bracket && (fullSize || flash)) {
        appendDiagnostic("RAW_STILL_BRACKET_DROPPED fullSize=" + std::to_string(fullSize ? 1 : 0) +
                         " flash=" + std::to_string(flash ? 1 : 0));
        bracket.reset();
    }
    const auto longExposure = fullSize || flash || bracket ? std::nullopt : camera->deferredCaptureExposure();
    // A press while earlier stills still hold the capture budget (a 200 MP
    // frame is 382 MiB until saved) waits for it instead of being refused.
    // Presses run on the capture queue; the session lock isn't held.
    uint64_t snapshotBytes = 0;
    {
        std::lock_guard<std::mutex> lock(mu_);
        snapshotBytes = capture_.single().rawSnapshotBytes();
    }
    if (snapshotBytes && !rawrcam::capture::persistence::canReserve(filesDir_, snapshotBytes, true)) {
        const auto start = std::chrono::steady_clock::now();
        const auto deadline = start + std::chrono::seconds(5);
        bool admitted = false;
        while (!admitted && std::chrono::steady_clock::now() < deadline) {
            std::this_thread::sleep_for(std::chrono::milliseconds(50));
            admitted = rawrcam::capture::persistence::canReserve(filesDir_, snapshotBytes, true);
        }
        appendDiagnostic("RAW_STILL_CAPTURE_BUDGET_WAIT admitted=" + std::to_string(admitted ? 1 : 0) + " waitedMs=" +
                         std::to_string(std::chrono::duration_cast<std::chrono::milliseconds>(
                                            std::chrono::steady_clock::now() - start)
                                            .count()));
    }
    // Burst sizing (Nov 14): this call blocked ~120 ms on most burst frames; where.
    const auto lockStart = std::chrono::steady_clock::now();
    std::unique_lock<std::mutex> lock(mu_);
    const auto lockAt = std::chrono::steady_clock::now();
    dngContext.autoKeyEv = appliedAutoKeyEv();
    if (dngContext.captureTone) {
        auto capturedTone = std::make_shared<tonemap::TonemapParams>(*dngContext.captureTone);
        // The frame is picked later; noise-limit by the latest viewfinder frame.
        applyAutoKey(*capturedTone, latestLiftNoise(capturedTone->aePostGain * std::exp2(capturedTone->exposureEV)));
        // X14U: the shutter-time tone is rebuilt from the UI's values; the LUT strength rides the live look.
        capturedTone->lutStrength = look_.toneParams().lutStrength;
        dngContext.captureTone = std::move(capturedTone);
    }
    // Long exposure: the viewfinder runs a shorter shutter, so the capture is
    // its own one-shot frame; wait for it instead of the next viewfinder frame.
    // X14U: armed before the request exists, so no frame can slip in between.
    // Flash: precapture (up to 1.5 s) + the still; an M flash at a long shutter adds its exposure.
    const auto flashWait = std::chrono::milliseconds(
        4500 + (flash ? camera->controlState().requestedExposureTimeNs / 1'000'000 : 0));
    if (flash) capture_.single().expectOptimizedFrameForNextRequest(flashWait);
    if (longExposure)
        capture_.single().expectOptimizedFrameForNextRequest(
            std::chrono::milliseconds(longExposure->exposureTimeNs / 1'000'000 + 1000));
    // A still queued in a one-burst set (Dec 14) gets its frame only once the whole set is queued and sent.
    const int64_t bracketBurstMs = bracket ? camera->bracketBurstWaitMs() : 0;
    if (bracket)
        capture_.single().expectOptimizedFrameForNextRequest(
            std::chrono::milliseconds(bracket->exposureTimeNs / 1'000'000 + 1000 + bracketBurstMs));
    // A bracket frame keeps its own exposure: its EXIF is the sensor's.
    if (!bracket && jpegRequested) markChosenIso(camera, jpegContext);
    const auto requestStart = std::chrono::steady_clock::now();
    const uint64_t requestId = capture_.requestSingle(std::move(dngContext), std::move(jpegContext), [this] {
        return ingressQueue_.latestTimestamp(realtime_.generation());
    });
    {
        const auto ms = [](auto a, auto b) { return std::chrono::duration<double, std::milli>(b - a).count(); };
        appendDiagnostic("RAW_STILL_REQUEST_TIMING requestId=" + std::to_string(requestId) +
                         " lockWaitMs=" + std::to_string(ms(lockStart, lockAt)) +
                         " toneMs=" + std::to_string(ms(lockAt, requestStart)) +
                         " requestMs=" + std::to_string(ms(requestStart, std::chrono::steady_clock::now())));
    }
    if (requestId != 0 && fullSize) {
        // Capture-stream lens: the photo is the full-size still this request asks for.
        // The sensor switch takes ~0.4 s at 50 MP; a 200 MP still takes ~1 s
        // on the telephoto and ~4.5 s on the main camera.
        auto wait = std::chrono::milliseconds(1500);
        {
            std::lock_guard<std::mutex> stillLock(fullSize_.mutex);
            fullSize_.requestIds.insert(requestId);
            if (fullSize_.context && uint64_t(fullSize_.context->geometry.rawBufferWidth) *
                                             fullSize_.context->geometry.rawBufferHeight >
                                         kFullSizeUltraPixels)
                wait = std::chrono::milliseconds(8000);
        }
        if (const auto exposure = camera->deferredCaptureExposure())
            wait += std::chrono::milliseconds(exposure->exposureTimeNs / 1'000'000);
        capture_.single().expectOptimizedFrame(requestId, wait);
        // Focus preparation consumes callback results; never wait under mu_.
        lock.unlock();
        const bool sent = camera->captureFullSize(requestId, 1);
        lock.lock();
        if (!sent) {
            capture_.single().failAcquisition(requestId, "full_size_preparation_failed");
            std::lock_guard<std::mutex> stillLock(fullSize_.mutex);
            fullSize_.requestIds.erase(requestId);
            appendDiagnostic("FULL_SIZE_SUBMIT_FAILED requestId=" + std::to_string(requestId));
        }
    }
    if (requestId != 0 && flash) {
        capture_.single().expectOptimizedFrame(requestId, flashWait);
        // The precapture wait reads callback results; never under mu_.
        lock.unlock();
        const bool sent = camera->captureFlash(requestId);
        lock.lock();
        if (!sent) {
            capture_.single().expectOptimizedFrame(requestId);
            appendDiagnostic("RAW_STILL_FLASH_SUBMIT_FAILED requestId=" + std::to_string(requestId));
        }
    }
    if (requestId != 0 && longExposure) {
        const auto waitMs = std::chrono::milliseconds(longExposure->exposureTimeNs / 1'000'000 + 1000);
        capture_.single().expectOptimizedFrame(requestId, waitMs);
        if (!camera->captureLongExposure(requestId, nullptr)) {
            // Nothing submitted: fall back to the viewfinder frame promptly.
            capture_.single().expectOptimizedFrame(requestId);
            appendDiagnostic("RAW_STILL_LONG_EXPOSURE_SUBMIT_FAILED requestId=" + std::to_string(requestId));
        }
    }
    if (requestId != 0 && bracket) {
        const auto waitMs = std::chrono::milliseconds(bracket->exposureTimeNs / 1'000'000 + 1000 + bracketBurstMs);
        capture_.single().expectOptimizedFrame(requestId, waitMs);
        if (!camera->captureBracketStill(requestId, *bracket)) {
            // A viewfinder frame would be the wrong exposure for the set: this frame fails instead.
            capture_.single().failAcquisition(requestId, "bracket_submit_failed");
            appendDiagnostic("RAW_STILL_BRACKET_SUBMIT_FAILED requestId=" + std::to_string(requestId));
        }
    }
    finalizeDeferredSurfaceDetach();
    return requestId;
}

void SessionEngine::setBracketViewfinder(int64_t meterExposureNs, int32_t meterSensitivity) {
    if (auto* camera = cameraControls_.controller()) camera->setBracketViewfinder(meterExposureNs, meterSensitivity);
}
bool SessionEngine::beginBracketBurst(int64_t setExposureNs) {
    auto* camera = cameraControls_.controller();
    return camera && camera->beginBracketBurst(setExposureNs);
}
int SessionEngine::submitBracketBurst() {
    auto* camera = cameraControls_.controller();
    if (!camera) return 0;
    std::vector<uint64_t> failed;
    const int sent = camera->submitBracketBurst(failed);
    if (!failed.empty()) {
        std::lock_guard<std::mutex> lock(mu_);
        for (const auto id : failed) capture_.single().failAcquisition(id, "bracket_burst_submit_failed");
        appendDiagnostic("RAW_STILL_BRACKET_BURST_SUBMIT_FAILED frames=" + std::to_string(failed.size()));
    }
    return sent;
}
void SessionEngine::setStillExposureOverride(int64_t exposureTimeNs, int32_t sensitivity) {
    if (auto* camera = cameraControls_.controller()) camera->setStillExposureOverride(exposureTimeNs, sensitivity);
}

void SessionEngine::prewarmStillBuffers(int count) {
    uint64_t bytes = 0;
    {
        std::lock_guard<std::mutex> lock(mu_);
        bytes = capture_.single().rawSnapshotBytes();
    }
    if (!bytes || count <= 0) return;
    std::thread([bytes, count] {
        rawrcam::capture::RawBufferPool::prewarm(static_cast<std::size_t>(bytes), static_cast<std::size_t>(count));
    }).detach();
}

void SessionEngine::armPrecapture(int maxFrames, int intervalMs) {
    capture_.single().armPrecapture(uint32_t(std::max(0, maxFrames)), uint32_t(std::max(1, intervalMs)));
}
int SessionEngine::precaptureHeld() { return int(capture_.single().precaptureHeld()); }
int SessionEngine::freezePrecapture() { return int(capture_.single().freezePrecapture()); }
int SessionEngine::beginPrecaptureDrain() { return int(capture_.single().beginPrecaptureDrain()); }
void SessionEngine::endPrecapture() { capture_.single().endPrecapture(); }

bool SessionEngine::stillCaptureHoldsCamera() {
    std::lock_guard<std::mutex> lock(mu_);
    return capture_.holdsCameraFrames();
}

std::string SessionEngine::pollDngWriteCompletion() {
    std::lock_guard<std::mutex> lock(mu_);
    return capture_.pollDng();
}

std::string SessionEngine::pollJpegWriteCompletion() {
    std::lock_guard<std::mutex> lock(mu_);
    const auto result = capture_.pollJpeg();
    finalizeDeferredSurfaceDetach();
    return result;
}

void SessionEngine::setPersistZslRingEnabled(bool enabled) {
    std::lock_guard<std::mutex> lock(mu_);
    capture_.multiframe().setPersistZslRingEnabled(enabled);
    LOGI("ZSL_RING enabled=%s", enabled ? "true" : "false");
}
void SessionEngine::setExperimentalMultiframeEnabled(bool enabled) {
    std::lock_guard<std::mutex> lock(mu_);
    multiframeWanted_ = enabled;
    if (enabled || !multiframePressInFlight_) applyMultiframeSwitchLocked();
}
void SessionEngine::applyMultiframeSwitchLocked() {
    if (capture_.multiframe().experimentalMultiframeEnabled() == multiframeWanted_) return;
    capture_.multiframe().setExperimentalMultiframeEnabled(multiframeWanted_);
    // Fill the bridge the ring copies from, so the toggle needs no camera
    // restart. Turning off keeps it until the next reconfigure drops it.
    if (multiframeWanted_) realtime_.ensureMultiframeBridge();
    LOGI("MULTIFRAME_EXPERIMENTAL enabled=%s", multiframeWanted_ ? "true" : "false");
}
rawr::local_tone::LiftNoise SessionEngine::liftNoiseFor(const metadata::FrameMetadataSnapshot& m, float renderGain,
                                                        std::uint32_t frames) noexcept {
    rawr::local_tone::LiftNoise n{};
    n.renderGain = renderGain;
    n.frames = std::max<std::uint32_t>(1u, frames);
    float shot = 0.0f, read = 0.0f;
    if (develop::rendered::resolveDenoiseNoise(m, shot, read)) {
        n.shot = shot;
        n.read = read;
    }
    return n;
}
void SessionEngine::setLocalTone(float shadowsEv, float highlightsEv, float sigma, unsigned coarsestMip, bool boostLocalContrast,
                                 float shadowDetail) {
    const float ev = std::isfinite(shadowsEv) && shadowsEv > 0.0f
                         ? std::clamp(shadowsEv, rawr::local_tone::kMinShadowsEv, rawr::local_tone::kMaxShadowsEv)
                         : 0.0f;
    localToneHighlightsEv_.store(std::isfinite(highlightsEv) ? std::clamp(highlightsEv, rawr::local_tone::kMinHighlightsEv, rawr::local_tone::kMaxHighlightsEv) : 2.0f, std::memory_order_relaxed);
    localToneSigma_.store(std::isfinite(sigma) ? std::clamp(sigma, 3.0f, 5.0f) : 5.0f, std::memory_order_relaxed);
    localToneMip_.store(std::clamp(coarsestMip, 6u, 8u), std::memory_order_relaxed);
    localToneBoost_.store(boostLocalContrast, std::memory_order_relaxed);
    localToneDetail_.store(std::isfinite(shadowDetail) ? std::clamp(shadowDetail, 0.0f, 1.0f) : 0.75f, std::memory_order_relaxed);
    localToneShadowsEv_.store(ev, std::memory_order_relaxed);
    LOGI("LOCAL_TONE shadowsEv=%.2f", ev);
}
void SessionEngine::setPersistentEngineEnabled(bool enabled) {
    std::lock_guard<std::mutex> lock(mu_);
    capture_.multiframe().setPersistentEngineEnabled(enabled);
    LOGI("PERSISTENT_ENGINE enabled=%s", enabled ? "true" : "false");
}
uint32_t SessionEngine::prepareExperimentalMultiframe(uint32_t maxFrames, bool rextureLongFrame) {
    {
        std::lock_guard<std::mutex> lock(mu_);
        multiframePressInFlight_ = true;
    }
    const auto frames = collectMultiframeBurst(maxFrames, rextureLongFrame);
    // Fewer than two frames is no merge: nothing further is started or cancelled. Otherwise the press ends in
    // startPreparedMultiframeCapture or cancelPreparedMultiframeCapture.
    if (frames < 2u) {
        std::lock_guard<std::mutex> lock(mu_);
        multiframePressInFlight_ = false;
        applyMultiframeSwitchLocked();
    }
    return frames;
}
uint32_t SessionEngine::collectMultiframeBurst(uint32_t maxFrames, bool rextureLongFrame) {
    // Long exposure (shutter past the viewfinder cap): the ZSL ring holds only
    // viewfinder frames, so the merge takes a burst
    // of post-shutter frames at that shutter (full-size stills below on a
    // capture-stream lens).
    if (const auto* controller = cameraControls_.controller()) {
        if (const auto exposure = controller->deferredCaptureExposure()) {
            if (!controller->hasFullSizeCapture())
                return prepareLongExposureBurst(maxFrames, exposure->exposureTimeNs);
        }
    }
    // Capture-stream lens: the ZSL ring holds only binned viewfinder frames;
    // the merge takes a burst of full-size stills requested now.
    if (const auto* controller = cameraControls_.controller(); controller && controller->hasFullSizeCapture()) {
        const uint32_t profileLimit = controller->fullSizeBurstLimit();
        const uint32_t cap = capture::fullSizeBurstCount(maxFrames, profileLimit);
        LOGI("MULTIFRAME_FULL_SIZE_PLAN requested=%u profileLimit=%u effective=%u sequential=%d",
             maxFrames, profileLimit, cap, controller->fullSizeBurstSequential() ? 1 : 0);
        // A lens whose HAL fails full-size bursts takes a single still instead.
        if (cap < 2u) {
            LOGI("MULTIFRAME_FULL_SIZE_SINGLE limit=%u", cap);
            return 0u;
        }
        return prepareFullSizeBurst(cap);
    }
    const uint32_t limit = std::min<uint32_t>(maxFrames, capture::kMaxBurstFrames);
    auto* controller = cameraControls_.controller();
    std::unique_lock<std::mutex> lock(mu_);
    auto& multiframe = capture_.multiframe();
    // Paulo (Rawr 17U): with earlier photos still being made, leaves places for the next ones (QuickPhotos.h).
    const uint32_t normalCount =
        multiframe.prepareExperimentalMultiframeOnShutter(limit, capture::multiframe::quickPhotosKeep());
    if (normalCount < 2u || !rextureLongFrame || limit < 3u || !controller) return normalCount;
    const auto base = multiframe.preparedReferenceMetadata();
    if (!base || base->sensitivity <= 0 || base->exposureTimeNs <= 0) return normalCount;
    const auto collector = multiframe.armRextureLongFrames(limit);
    if (!collector) return normalCount;
    const auto requestId = collector->requestId();
    lock.unlock();
    std::vector<capture::multiframe::FrozenBurst> frames;
    try {
        if (controller->captureRextureLongFrames(requestId, *base, collector->expected())) {
            // Up to two capped handheld exposures, plus preview requests already in flight.
            frames = collector->take(std::chrono::steady_clock::now() + std::chrono::milliseconds(650));
        }
    } catch (const std::exception& e) {
        LOGW("MULTIFRAME_REXTURE_LONG_FRAME_ACQUIRE_FAIL %s", e.what());
    }
    lock.lock();
    multiframe.abandonBracket(requestId);
    std::uint32_t appended = 0;
    for (auto& frame : frames)
        if (multiframe.appendRextureLongFrame(std::move(frame), limit)) ++appended;
    LOGI("MULTIFRAME_REXTURE_LONG_FRAME_RESULT request=%llu expected=%u received=%zu accepted=%u",
         static_cast<unsigned long long>(requestId), collector->expected(), frames.size(), appended);
    return multiframe.preparedFrameCount();
}
// Dec 14 (user: a 30-frame Rexture at 30 s on 3.2x could not be stopped): the shutter shows a stop square while one runs.
bool SessionEngine::longExposureBurstActive() {
    std::lock_guard<std::mutex> lock(longBurstMu_);
    return !longBurstCollector_.expired();
}
bool SessionEngine::stopLongExposureBurst() {
    std::shared_ptr<rawrcam::capture::multiframe::BracketCollector> collector;
    {
        std::lock_guard<std::mutex> lock(longBurstMu_);
        collector = longBurstCollector_.lock();
        longBurstCollector_.reset();
    }
    if (!collector) return false;
    // Stop the camera first (frames still exposing / queued are dropped), then end the wait: take() returns
    // the frames already in, and they merge as a shorter burst.
    if (auto* controller = cameraControls_.controller()) controller->abortLongExposure();
    collector->abandon();
    LOGI("MULTIFRAME_LONG_BURST_STOP request=%llu", static_cast<unsigned long long>(collector->requestId()));
    return true;
}
uint32_t SessionEngine::prepareLongExposureBurst(uint32_t maxFrames, int64_t exposureTimeNs) {
    auto* controller = cameraControls_.controller();
    if (!controller) return 0u;
    std::shared_ptr<rawrcam::capture::multiframe::BracketCollector> collector;
    {
        std::lock_guard<std::mutex> lock(mu_);
        collector = capture_.multiframe().armLongExposureBurst(std::min<uint32_t>(maxFrames, capture::kMaxBurstFrames));
    }
    if (!collector) return 0u;
    {
        std::lock_guard<std::mutex> lock(longBurstMu_);
        longBurstCollector_ = collector;
    }
    const auto requestId = collector->requestId();
    const auto abandon = [&] {
        std::lock_guard<std::mutex> lock(mu_);
        capture_.multiframe().abandonBracket(requestId);
    };
    if (!controller->captureLongExposure(requestId, nullptr, collector->expected())) {
        abandon();
        LOGW("MULTIFRAME_LONG_BURST_SUBMIT_FAIL request=%llu", static_cast<unsigned long long>(requestId));
        return 0u;
    }
    // The frames queue behind the preview requests in flight: allow each its
    // exposure plus a second.
    const auto deadline = std::chrono::steady_clock::now() +
                          std::chrono::milliseconds(int64_t(collector->expected()) * (exposureTimeNs / 1'000'000 + 1000));
    auto taken = collector->take(deadline);
    abandon();
    rawrcam::capture::multiframe::FrozenBurst burst;
    for (auto& f : taken) {
        if (f.frames.size() != 1u || f.refs.size() != 1u || f.metadata.size() != 1u || f.colors.size() != 1u ||
            !f.snapshot)
            continue;
        if (!burst.snapshot)
            burst.snapshot = std::move(f.snapshot);
        else
            burst.extraSnapshots.push_back(std::move(f.snapshot));
        burst.refs.push_back(f.refs.front());
        burst.frames.push_back(f.frames.front());
        burst.metadata.push_back(std::move(f.metadata.front()));
        burst.colors.push_back(std::move(f.colors.front()));
    }
    LOGI("MULTIFRAME_LONG_BURST_FRAMES request=%llu expected=%u received=%zu exposureNs=%lld",
         static_cast<unsigned long long>(requestId), collector->expected(), burst.frames.size(),
         static_cast<long long>(exposureTimeNs));
    // Fewer than two frames is no merge: the press falls back to a single still.
    if (burst.frames.size() < 2u) return 0u;
    burst.referenceIndex = static_cast<std::uint32_t>(burst.frames.size() / 2u);
    burst.referenceMetadata = burst.metadata[burst.referenceIndex];
    burst.referenceColor = burst.colors[burst.referenceIndex];
    const auto prepared = static_cast<uint32_t>(burst.frames.size());
    std::lock_guard<std::mutex> lock(mu_);
    return capture_.multiframe().adoptPreparedCapture(
               std::make_unique<rawrcam::capture::multiframe::PendingMultiframeCapture>(std::move(burst)))
               ? prepared
               : 0u;
}
uint64_t SessionEngine::startPreparedMultiframeCapture(
    rawrcam::encoding::dng::DngCaptureContext baseDng, rawrcam::encoding::dng::DngCaptureContext mergedDng,
    rawrcam::capture::JpegCaptureRequest mergedJpeg, bool dumpRzslRequested,
    rawrcam::capture::multiframe::MultiframeTuning tuning,
    rawrcam::capture::multiframe::MultiframeBaseFrameMode baseFrameMode) {
    uint64_t requestId = 0;
    if (mergedJpeg.output.outputFd.valid()) markChosenIso(cameraControls_.controller(), mergedJpeg);
    {
        std::lock_guard<std::mutex> lock(mu_);
        // Noise limit for the merge: the reference frame's noise model at
        // its render gain over the frames merged.
        auto tone = look_.toneParams();
        rawr::local_tone::LiftNoise noise{};
        if (const auto reference = capture_.multiframe().preparedReferenceMetadata()) {
            const std::uint32_t frames = capture_.multiframe().preparedFrameCount();
            noise = liftNoiseFor(*reference, pipelineCallbacks_.postGainFor(*reference) * std::exp2(tone.exposureEV),
                                 frames);
        }
        applyAutoKey(tone, noise);
        if (baseDng.captureTone) {
            auto capturedTone = std::make_shared<tonemap::TonemapParams>(*baseDng.captureTone);
            applyAutoKey(*capturedTone, noise);
            capturedTone->lutStrength = tone.lutStrength;
            baseDng.captureTone = std::move(capturedTone);
        }
        if (mergedDng.captureTone) {
            auto capturedTone = std::make_shared<tonemap::TonemapParams>(*mergedDng.captureTone);
            applyAutoKey(*capturedTone, noise);
            capturedTone->lutStrength = tone.lutStrength;
            mergedDng.captureTone = std::move(capturedTone);
        }
        baseDng.autoKeyEv = tone.adaptiveTone.liftEv;
        mergedDng.autoKeyEv = baseDng.autoKeyEv;
        requestId = capture_.multiframe().startPreparedMultiframeCapture(
            std::move(baseDng), std::move(mergedDng), std::move(mergedJpeg), dumpRzslRequested, tuning, baseFrameMode,
            tone, look_.requestedFilmEnabled(), look_.filmLook());
        multiframePressInFlight_ = false;
        applyMultiframeSwitchLocked();
    }
    return requestId;
}
void SessionEngine::cancelPreparedMultiframeCapture() {
    std::lock_guard<std::mutex> lock(mu_);
    capture_.multiframe().cancelPreparedMultiframeCapture();
    multiframePressInFlight_ = false;
    applyMultiframeSwitchLocked();
}

}  // namespace rawrcam::session
