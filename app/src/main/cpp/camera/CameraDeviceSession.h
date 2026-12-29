#pragma once
#include <android/native_window.h>
#include <camera/NdkCameraManager.h>
#include <media/NdkImageReader.h>

#include <chrono>
#include <functional>
#include <map>
#include <mutex>
#include <string>
#include <vector>
#include <optional>

#include "camera/CameraBackend.h"
#include "camera/CameraCallbacks.h"
#include "camera/CameraRequestPipeline.h"
#include "camera/SessionRecipe.h"
#include "camera/SessionRecipeLog.h"
#include "camera/CameraRouting.h"
#include "metadata/CameraContextMetadata.h"
namespace rawrcam::camera {
struct CameraReaderRetirement {
    uint64_t generation = 0;
    bool destroy = false;
};
class CameraDeviceSession final {
   public:
    using Diagnostic = std::function<void(const std::string&)>;
    CameraDeviceSession();
    ~CameraDeviceSession();
    CameraDeviceSession(const CameraDeviceSession&) = delete;
    CameraDeviceSession& operator=(const CameraDeviceSession&) = delete;
    // Reads characteristics and negotiates the RAW stream. Returns the route
    // with `stream` resolved, or nullopt when the camera can't be used.
    std::optional<LensRoute> select(const LensRoute&, const Diagnostic&);
    CameraControlState initialControls(const LensRoute& route) const;
    // Releases the controller lock while waiting; stillCurrent is checked with
    // that lock held before touching session state after each wait.
    bool open(const LensRoute&, CameraCallbacks&, const Diagnostic&, std::unique_lock<std::mutex>&,
              const std::function<bool()>& stillCurrent);
    // The recipe fixes the session's structure: templates, the companion (a small discarded output next to
    // RAW; some HALs, MediaTek among them, accept a RAW-only session but never deliver a RAW buffer), the
    // aux JPEG, the startup delay and how long the vendor gate is held.
    bool createSession(ANativeWindow*, const std::optional<LensRoute>&, const SessionRecipe&, const CameraControlState&,
                       const CameraMeteringRequest&, CameraCallbacks&, CameraRequestPipeline&, const Diagnostic&,
                       const std::function<bool(int32_t)>& waitForStartup);
    bool retire(std::unique_lock<std::mutex>&, std::optional<std::chrono::milliseconds>, const char*,
                const Diagnostic&);
    void forceRetire(const char*, const Diagnostic&);
    CameraReaderRetirement release(const Diagnostic&);
    void sessionClosed(uint64_t generation, const void* session);
    void rollbackUnacceptedContext() noexcept;
    void setRawWindow(ANativeWindow* window) noexcept {
        rawWindow_ = window;
        readerGeneration_ = generation_;
    }
    // Window of LensRoute::photoStream: a session output no repeating request targets.
    void setCaptureWindow(ANativeWindow* window) noexcept { captureWindow_ = window; }
    bool stopViewfinderForPhotos() const noexcept { return stopViewfinderForPhotos_; }
    bool hasCaptureStream() const noexcept { return captureConfigured_; }
    // The viewfinder is the camera-processed companion (X14U 3x 50 MP "Camera preview"), not the RAW stream.
    bool companionViewfinderActive() const noexcept { return companionViewfinderReader_ != nullptr; }
    // X14U probe (Nov 26, debug.rawr.probe50 1): a lens with a photo stream runs without its RAW viewfinder stream;
    // the repeating request targets the companion only and the photo stream is the single RAW stream (PhotonVidCam's
    // 3x 50 MP layout). No viewfinder picture: the probe only checks AF and the full-size still.
    bool probe50() const noexcept { return probe50_; }
    // Stage 2 viewfinder: in the probe layout the companion's frames go to `frame` (it takes ownership of the
    // AImage and deletes it once drawn) instead of being dropped. `released` is called before the companion reader
    // is deleted, so the sink can wait for its GPU work and delete the AImage it still holds.
    void setCompanionSink(std::function<void(AImage*)> frame, std::function<void()> released) {
        std::lock_guard<std::mutex> lock(companionSinkMutex_);
        companionSink_ = std::move(frame);
        companionReleased_ = std::move(released);
    }
    // Burst of full-size stills (one per exposure, tagged tagId): copies of the
    // repeating request that also fill the capture stream, with STILL_CAPTURE
    // intent and the lens's still-scope keys.
    bool captureFullSize(CameraRequestPipeline&, const CameraControlState&,
                         const std::vector<CameraRequestPipeline::BracketExposure>&, uint64_t tagId, const Diagnostic&);
    // A lens with decision-scope keys repeats a decision request before its
    // full-size stills: a copy of the repeating request at the lowest ISO
    // carrying those keys, filling only the companion YUV. The vivo HAL
    // decides between the full-size and the binned readout only on a
    // viewfinder frame with com.vivo.current_ui_module 74, from that frame's
    // gain, and keeps the decision for later stills (of any app). The RAW
    // viewfinder stream must not receive such frames (device error). Once a
    // decision frame is in, the caller stops repeating for the stills
    // (stopRepeating) and restores the normal repeating request after them:
    // a still over ~4 s fails (device error) while the RAW viewfinder repeats,
    // and frames repeating through it complete before it, so the NDK drops
    // the still's out-of-order result.
    bool hasFullSizeDecision() const noexcept;
    bool repeatFullSizeDecision(CameraRequestPipeline&, const CameraControlState&, uint64_t tagId, const Diagnostic&);
    bool stopRepeating(const Diagnostic&);
    bool hasDevice() const noexcept { return device_ != nullptr; }
    bool hasSession() const noexcept { return session_ != nullptr; }
    CameraRequest* request() const noexcept { return request_.get(); }
    CameraSessionDriver* session() const noexcept { return session_.get(); }
    // The camera API of the open device ("native" or "java").
    const char* backendName() const noexcept { return device_ ? device_->backendName() : "none"; }
    CameraSessionCallbackContext* callbackContext() const noexcept { return sessionContext_; }
    uint64_t generation() const noexcept { return generation_; }
    const metadata::CameraContextMetadataPtr& cameraContext() const noexcept { return cameraContext_; }
    // Static black/white levels for the running session (from the lens
    // profile); nullopt means dynamic levels.
    const std::optional<LevelOverride>& captureStaticLevels() const noexcept { return captureStaticLevels_; }
    const std::optional<LevelOverride>& staticLevels() const noexcept { return staticLevels_; }
    // True when profile session keys changed the sensor readout, so reported
    // sensitivity no longer maps 1:1 onto requested sensitivity.
    bool sensorModeOverridden() const noexcept { return sessionKeysApplied_; }
    // Removes the companion target from the repeating request; the stream stays
    // configured. True when a target was removed (resubmit to apply).
    bool detachCompanionTarget(const Diagnostic&);
    // X14U (Dec 2, aperture probe): applies a route's request-scope keys to the live repeating request and to the
    // stills, without a new session (the lens's aperture key between camera-0 stops). True when every key was set;
    // the caller resubmits the repeating request.
    bool updateRequestKeys(const std::vector<CameraKeySetting>& keys, const std::string& cameraId, const Diagnostic&);
    // X14U (Dec 27, LiveRoute.h): the RAW streams the running lens lists, and its colour profile changed in place: the
    // frames from now on carry a new context (same generation), the ones on their way keep theirs. Under the
    // controller's lock, like everything that reads the context.
    const std::vector<geometry::RawStreamOption>& rawStreams() const noexcept { return rawStreams_; }
    void updateColour(const LensRoute& route, const Diagnostic&);
    // Integer value of a vendor result tag, looked up by name once per open
    // camera; nullopt when the camera or this result lacks it.
    std::optional<int64_t> vendorResultValue(const ACameraMetadata* result, const std::string& name);
    const std::string& stillGate() const noexcept { return stillGate_; }
    // Logs, once per session, what the first capture result returned for each
    // profile key (CAMERA_KEY_RESULT).
    void logKeyResultsOnce(const ACameraMetadata* result, const Diagnostic& diag);

   private:
    void releaseRequestOutputs(bool orphan) noexcept;
    void releaseCharacteristics() noexcept;
    // Adds the companion YUV output and request target; false leaves the session RAW-only.
    // size: the lens profile's companion size; nullopt uses the RAW-aspect companion choice.
    bool addCompanionStream(const std::string& physicalCameraId, uint32_t rawWidth, uint32_t rawHeight,
                            const CompanionRecipe& companion, int64_t streamUseCase, std::vector<SessionOutput>& outputs,
                            const Diagnostic&);
    // Adds an output no request targets (LensRoute::auxJpegSize).
    bool addAuxJpegStream(const std::pair<uint32_t, uint32_t>& size, std::optional<uint64_t> usage,
                          int64_t streamUseCase, std::vector<SessionOutput>& outputs, const Diagnostic&);
    // The configured session as facts for the CAMERA_SESSION_RECIPE line.
    SessionRecipeFacts recipeFacts(const std::optional<LensRoute>& selected, const SessionRecipe& recipe,
                                   RequestTemplate repeatingTemplate) const;
    void closeDeviceDetached(std::function<void()> afterClose);
    // Releases a vendor gate taken for a device that never opened or is already gone.
    void releaseHeldGate() noexcept;
    ACameraManager* manager_ = nullptr;
    std::unique_ptr<CameraDeviceDriver> device_;
    std::unique_ptr<CameraSessionDriver> session_;
    // A session that has reported closed (or was retired), kept until teardown frees its outputs.
    std::unique_ptr<CameraSessionDriver> closedSession_;
    std::unique_ptr<CameraRequest> request_;
    std::unique_ptr<CameraRequest> sessionParameters_;
    ANativeWindow* captureWindow_ = nullptr;
    bool captureConfigured_ = false;
    std::vector<CameraKeySetting> stillKeys_;
    std::string stillKeysCameraId_;
    std::string stillGate_;  // the recipe's vendor gate: its preset adds per-still keys and result probes
    AImageReader* companionReader_ = nullptr;
    // Companion frames for the probe viewfinder (listener thread -> sink). The listener context outlives readers.
    struct CompanionListener {
        CameraDeviceSession* owner = nullptr;
    };
    CompanionListener companionListener_{this};
    std::mutex companionSinkMutex_;
    std::function<void(AImage*)> companionSink_;
    std::function<void()> companionReleased_;
    AImageReader* companionViewfinderReader_ = nullptr;  // the reader whose frames go to the sink
    void retireCompanionViewfinder() noexcept;
    ANativeWindow* companionWindow_ = nullptr;  // set once the companion is part of the session
    bool companionTargeted_ = false;
    // What addCompanionStream configured, for the session recipe log line.
    std::optional<SessionRecipeFacts::Companion> companionFacts_;
    // The lens profile's companion: also targeted by full-size stills.
    bool companionFromProfile_ = false;
    bool companionDetachable_ = false;
    bool profileCompanionTargeted_ = true;
    bool captureStillTemplate_ = true;
    bool photoIncludePreview_ = true;
    bool stopViewfinderForPhotos_ = false;
    AImageReader* auxJpegReader_ = nullptr;
    bool auxJpegConfigured_ = false;
    ACameraMetadata* characteristics_ = nullptr;
    bool lensOis_ = false;  // see CameraControlCapabilities::lensOis
    ANativeWindow* rawWindow_ = nullptr;
    bool probe50_ = false;
    bool probe50RawOnlyStill_ = false;  // probe value 2: stills target the RAW only
    CameraSessionCallbackContext* sessionContext_ = nullptr;
    CameraDeviceCallbackContext* deviceContext_ = nullptr;
    // The colour of [cameraContext_]: the lens profile's .dcp, else the camera's own.
    void applyColour(metadata::CameraContextMetadata& context, const LensRoute& route, const Diagnostic&) const;
    std::vector<geometry::RawStreamOption> rawStreams_;
    metadata::StaticColorCalibration cameraColour_{};  // without a .dcp
    metadata::CameraContextMetadataPtr cameraContext_;
    std::optional<LevelOverride> staticLevels_, captureStaticLevels_;
    bool sessionKeysApplied_ = false;
    uint64_t generation_ = 0, readerGeneration_ = 0, closeGeneration_ = 0;
    bool closePending_ = false, forcedRetire_ = false;
    std::string heldGate_;  // LensRoute::vendorGate held for the open device.
    std::map<std::string, std::optional<uint32_t>> vendorTags_;  // name -> tag of the open camera
    // Profile keys of the running session, read back from its first capture result.
    std::vector<CameraKeySetting> resultKeys_;
    std::string resultKeysLensId_;
    std::string resultKeysCameraId_;
    bool resultKeysPending_ = false;
    std::condition_variable closed_;
};
}  // namespace rawrcam::camera
