#include "camera/RawrAeSeed.h"
#include "camera/ShotHandover.h"
#include "camera/NativeCameraController.h"
#include "video/VideoRate.h"
#include "camera/FaceOptions.h"
#include "camera/FarFocusCheck.h"
#include "camera/JavaCameraDriver.h"
#include "capture/BurstLimits.h"
#include "capture/multiframe/MergeExposure.h"

#include <android/log.h>
#include <camera/NdkCameraMetadata.h>
#include <camera/NdkCameraMetadataTags.h>
#include <sys/system_properties.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdlib>
#include <condition_variable>
#include <cstdio>
#include <fstream>
#include <iomanip>
#include <map>
#include <mutex>
#include <optional>
#include <set>
#include <sstream>
#include <string_view>
#include <thread>
#include <utility>

#include "camera/CameraCallbacks.h"
#include "camera/CameraControlCapabilities.h"
#include "camera/CameraDeviceSession.h"
#include "camera/CameraFocusControls.h"
#include "camera/CameraProfileJson.h"
#include "camera/LiveRoute.h"
#include "camera/CameraRequestPipeline.h"
#include "camera/CameraResultProcessor.h"
#include "camera/CameraStartLadder.h"
#include "camera/CameraWhiteBalanceControls.h"
#include "camera/FullSizeSequence.h"
#include "camera/SessionRecipe.h"
#include "camera/VendorGatePreset.h"
#include "camera/SensitivityProbeStartup.h"
#include "camera/StillFocus.h"
#include "camera/StillExposureGuard.h"
#include "camera/ViewfinderExposure.h"
#include "color/RawrAutoExposure.h"
#include "geometry/OrientationTransform.h"
#include "metadata/MetadataDiagnostics.h"

namespace rawrcam::camera {
namespace {
constexpr const char* kTag = "RawrCamCameraNDK";
constexpr uint64_t kDngOnlyPixels = 100'000'000;  // 200 MP full-size stills: DNG only.
#define CAMI(...) __android_log_print(ANDROID_LOG_INFO, kTag, __VA_ARGS__)
#define CAME(...) __android_log_print(ANDROID_LOG_ERROR, kTag, __VA_ARGS__)

std::string systemProperty(const char* name) {
    char value[PROP_VALUE_MAX] = {};
    __system_property_get(name, value);
    return value;
}

// `adb shell setprop debug.rawr.camera_profile generic|<built-in id>|file:<absolute path>`
// overrides the device's matched built-in profile (and any user lens profile)
// for bring-up on new devices. A file is a profile JSON the app can read (its own
// files directory), for running an exact recipe without going through the lens editor.
const std::string& profileIdFromSetprop() {
    static const std::string overridden = [] {
        const std::string value = systemProperty("debug.rawr.camera_profile");
        return isBuiltInProfileId(value) || value.rfind("file:", 0) == 0 ? value : std::string();
    }();
    return overridden;
}

// The profile named by a file: override; nullopt (with the reason) when it can't be read or parsed.
std::optional<CameraProfile> profileFromSetpropFile(std::string* error) {
    const auto& value = profileIdFromSetprop();
    if (value.rfind("file:", 0) != 0) return std::nullopt;
    std::ifstream in(value.substr(5));
    if (!in) {
        *error = "unreadable " + value.substr(5);
        return std::nullopt;
    }
    std::stringstream text;
    text << in.rdbuf();
    return parseCameraProfile(text.str(), error);
}

ProfileMatch deviceProfileMatch() {
    return matchBuiltInProfile([](const std::string& name) { return systemProperty(name.c_str()); });
}

const std::string& activeProfileId(const ProfileMatch& match) {
    const auto& overridden = profileIdFromSetprop();
    return isBuiltInProfileId(overridden) ? overridden : match.profileId;
}

CameraProfile initialProfile(const ProfileMatch& match) {
    std::string error;
    if (auto file = profileFromSetpropFile(&error)) return std::move(*file);
    if (!error.empty()) CAME("CAMERA_PROFILE_FILE_REJECTED %s", error.c_str());
    return builtInCameraProfile(activeProfileId(match));
}

std::string describeRoute(const LensRoute& route) { return serializeCameraProfile({"", {route}}); }
// X14U (Dec 2): two routes that are the same once request-scope key values are ignored (same camera, streams,
// session keys and recipe; only per-request vendor key values differ).
// X14U (Dec 2): the f-number a route sends in com.xiaomi.lens.aperture (0 when it sends none).
double requestApertureOf(const LensRoute& route) {
    for (const auto& k : route.vendorKeys)
        if (k.enabled && k.scope == CameraKeySetting::Scope::Request && k.tag == "com.xiaomi.lens.aperture" &&
            !k.values.empty())
            return k.values.front();
    return 0.0;
}
bool sameExceptRequestKeys(const LensRoute& a, const LensRoute& b) {
    auto strip = [](LensRoute r) {
        for (auto& k : r.vendorKeys)
            if (k.scope == CameraKeySetting::Scope::Request) {
                k.values.clear();
            }
        return describeRoute(r);
    };
    return strip(a) == strip(b);
}

}  // namespace

namespace {
bool prop01(const char* name) {
    char value[PROP_VALUE_MAX] = {};
    return __system_property_get(name, value) > 0 && value[0] == '1';
}
int64_t propInt(const char* name, int64_t fallback) {
    char value[PROP_VALUE_MAX] = {};
    if (__system_property_get(name, value) <= 0) return fallback;
    char* end = nullptr;
    const long long v = std::strtoll(value, &end, 10);
    return end != value ? int64_t(v) : fallback;
}
bool mfStillUsesRequested() {
    char value[PROP_VALUE_MAX] = {};
    return __system_property_get("debug.rawr.mf_still_requested", value) > 0 && value[0] == '1';
}
}  // namespace

struct NativeCameraController::Impl final : CameraEventSink {
    explicit Impl(PreviewCallbacks cb)
        : callbacks(std::move(cb)),
          ndkCallbacks(*this),
          requests([this](const std::string& line) { diag(line); }),
          results([this](const std::string& line) { diag(line); }) {
        // Unverified: matched a model nobody has tested these lenses on yet.
        diag("CAMERA_PROFILE_BUILTIN profile=" + builtInMatch.profileId + " model=" + deviceModel +
             " rule=" + builtInMatch.rule + " verified=" + (builtInMatch.verified ? "true" : "false") +
             " override=" + (profileIdFromSetprop().empty() ? "none" : profileIdFromSetprop()));
        publishProfileLocked();
    }
    ~Impl() {
        shutdown();
        ndkCallbacks.revoke();
    }
    CameraDeviceSession deviceSession;
    PreviewCallbacks callbacks;
    CameraCallbacks ndkCallbacks;
    CameraRequestPipeline requests;
    CameraResultProcessor results;

    CameraControlState control{};
    CameraFocusControls focusControls;
    CameraSpotMeteringControls spotMetering;
    // X14U (Dec 2): the video shutter offers 1/50, 1/100... too (50 Hz banding).
    CameraCadencePolicy cadencePolicy = [] {
        CameraCadencePolicy policy;
        policy.setFlickerShutters(true);
        return policy;
    }();
    mutable std::mutex mutex;
    std::condition_variable captureChanged;
    FullSizeSequence fullSizeSequence;
    bool preparingFocus = false;
    uint64_t focusScanNoted = 0;  // focusEpoch of the scan whose end is in the log
    int64_t singleWaitSinceMs = 0;  // Continuous AF off (singleFocusLocked): waiting for the first focus since
    std::optional<float> restingAt;  // the distance the resting lens reported, for the log
    bool restMoveNoted = false;
    std::optional<SensorPoint> lockPoint;  // the last tap's or lock's point on the sensor; none for a lock in place
    bool relockPending = false;            // AF-L came back with a new session (relockLocked)
    int64_t relockSinceMs = 0;
    std::optional<float> lockDistance;  // reported at a lock that isn't held by distance, for the log
    bool lockMoveNoted = false;
    bool focusSweepOn = false;  // Focus check
    FarFocusCheck farCheck;     // a far tap on the 1x lens: is infinity sharper?
    float farCheckInfinity = 0.0f;
    uint64_t farCheckEpoch = 0, farCheckGeneration = 0, farCheckStartNs = 0;
    // Continuous AF as the log last saw it (noteContinuousLocked).
    int continuousState = -1;
    float continuousDiopters = -1.0f;
    int64_t continuousNotedMs = 0;
    std::optional<float> fullSizeFocusDistance;
    bool retainFullSizeFocus = false;
    // Preview frames left with the lens held after a single full-size still.
    int focusHoldFramesLeft = 0;
    bool prelockActive = false;
    static constexpr int kFocusHoldFrames = 20;
    static constexpr int kFocusHoldHiddenFrames = 4;
    // The decision frame submitted before a full-size still, until its result
    // (or failure) arrives.
    enum class FullSizeDecision : uint8_t { None, Waiting, Seen, Failed };
    FullSizeDecision fullSizeDecision = FullSizeDecision::None;
    // The viewfinder request is replaced (decision request, then nothing) while
    // full-size stills are in flight (CameraDeviceSession::repeatFullSizeDecision).
    bool fullSizeDecisionRepeating = false;
    // X14U 50 MP shot: the carry state the repeating request was last built with (ShotHandover pin).
    bool carrySubmitted = false;
    uint64_t probe50Results = 0;  // X14U 50 MP probe: results seen (log thinning)
    StillExposureGuard stillExposureGuard;
    std::function<void()> pendingFocus;
    std::function<void()> pendingFocusMode;
    // Bounded retire for worker-driven stop/start-failure paths. Healthy
    // retires complete in ~0.4s; beyond this the HAL is wedged (fatal device
    // error with no onClosed) and the caller force-retires instead of
    // blocking cameraWorker forever.
    static constexpr std::chrono::milliseconds kStopRetireTimeout{4000};
    std::chrono::milliseconds stopRetireTimeout() const {
        const std::string prop = systemProperty("debug.rawr.stop_close_ms");
        const int ms = prop.empty() ? 1200 : std::atoi(prop.c_str());
        return std::chrono::milliseconds(std::clamp(ms, 200, 4000));
    }
    bool active = false;
    bool starting = false;
    bool shutDown = false;
    // Empty or unknown lens ids resolve to the profile's first lens at start.
    std::string lensId;
    // Built-in profile for this device model until the app supplies the
    // user's lens profile (setProfile).
    const std::string deviceModel = systemProperty("ro.product.model");
    const ProfileMatch builtInMatch = deviceProfileMatch();
    CameraProfile profile = initialProfile(builtInMatch);
    std::string preferredCameraId;
    // cameraId/physicalCameraId routes whose HAL rejected the companion YUV
    // stream; they start RAW-only for the rest of this process.
    // Configure-time RAW-only retry for routes the start ladder doesn't cover
    // (capture-stream routes, whose companion is required).
    std::set<std::string> rawOnlyRoutes;
    CameraStartLadder startLadder;
    // Generation the start ladder watches for its first frame; 0 = none. Lets
    // per-frame and capture-failure callbacks skip the mutex.
    std::atomic<uint64_t> ladderGeneration{0};
    std::string accessRoute = "direct";
    uint32_t fullSizeBurstLimit = 0;
    bool fullSizeBurstSequential = false;
    bool oisEnabledPreference = true;
    bool faceDetectionPreference = true;
    // User preference to bypass Camera2 AE priority; the HAL's advertised
    // support is kept so the preference can be turned back off live.
    bool aePriorityDisabledPreference = false;
    bool halShutterPriority = false;
    bool halIsoPriority = false;
    uint8_t antibandingPreference = ACAMERA_CONTROL_AE_ANTIBANDING_MODE_AUTO;
    NativeCameraController::RawrAeConfig rawrAeConfig;
    // Frame lane -> camera lane: latest solved pair packed as
    // exposureNs << 24 | ISO, so a tick never reads a torn pair (0 = none).
    std::atomic<uint64_t> rawrAePending{0};
    std::atomic<bool> exposureHeld{false};  // X14U (Dec 25): lock-free for the frame lane
    std::atomic<bool> rawrAeSettled{false};
    std::atomic<float> rawrAeDigitalGainEv{0.0f};
    std::atomic<float> rawrAeShownEv{0.0f};  // X14U: the shown exposure over the pair (gain and headroom)
    std::atomic<int32_t> rawrAeRequestIso{0};  // Dec 16: the latest rawr AE request ISO  // the latest rawr AE solution's gain past the analog maximum
    int64_t rawrAeHoldUntilMs = 0;  // X14U: live aperture change (guarded by mutex)
    // X14U (Dec 23, lens switch flash): the session's f-number, and whether rawr AE's pair is a seed carried over from
    // the previous lens (kept until the new lens's first solved pair). Guarded by mutex.
    double sessionApertureF = 0.0;
    bool rawrAeSeeded = false;
    std::optional<LensRoute> sessionRoute;  // X14U: for the ISO scale (a same-camera restart may seed, sameIsoScale)
    // X14U: rawr AE's last solved pair (it goes inactive when a session stops, before the restart that seeds from it).
    int64_t lastRawrAeExposureNs = 0;
    int32_t lastRawrAeSensitivity = 0;
    int64_t lastRawrAeMs = 0;     // when rawr AE last ran
    bool startCovered = false;    // the next start is behind the viewfinder's blur (app start, back to the app, lens change)
    // X14U (Dec 27, user: Video to Photo takes 2-3 times longer): after a change between photo and video nothing goes to
    // the running session until this time. The new frame rate made the camera service rebuild a session that the lens
    // profile, a few ms later, closed anyway: closing took 1.8 s instead of 0.2. 0 = no hold.
    static constexpr int64_t kCadenceHoldMs = 150;
    static constexpr int64_t kRelockAfterMs = 600;
    int64_t cadenceHoldUntilMs = 0;
    const char* cadenceRestart = nullptr;  // the change also needs a new session (60 fps), if the profile brings none
    bool rawrAeTakeover = false;  // this session: the camera's exposure first (takeOverCameraAeLocked); nothing covers it
    double rawrAeSeedShownLog = 0.0;  // the carried-over exposure as shown, log2(ns x ISO), while rawrAeSeeded
    std::atomic<bool> cameraAeRunning{false};  // the latest frame ran the camera's own AE
    // Last mains flicker Camera2 detected (1 = 50 Hz, 2 = 60 Hz); sticky,
    // AE OFF frames may stop reporting it.
    std::atomic<int32_t> lastSceneFlicker{0};
    mutable std::mutex rawrAeContextMutex;  // never held across camera calls
    NativeCameraController::RawrAeContext rawrAePublished;
    int autoMinFpsPreference = 15;
    int recordingFpsPreference = 0;
    // Ingress toggle, mirrored from SessionEngine for diagnostics. The bridge
    // allocation / AHB reader usage is fixed at session configure time, so the
    // value logged at SELECTION is the one this session configures with —
    // provided the setter ran before start (guaranteed by the Kotlin
    // start-gate for the initial sync).
    bool experimentalZeroCopyEnabled = false;
    std::atomic<uint64_t> companionDetachGeneration{0};
    void diag(const std::string& line) {
        CAMI("%s", line.c_str());
        if (callbacks.diagnostic) callbacks.diagnostic(line);
    }

    void setActive(bool value) {
        std::unique_lock<std::mutex> lock(mutex);
        if (active == value) return;
        active = value;
        if (active) {
            startCovered = true;
            startLocked(lock);
            return;
        }
        // Bounded wait: after a fatal device error (e.g. ERROR_CAMERA_DEVICE
        // from a stop racing a start) onClosed may never arrive. An
        // indefinite wait wedged cameraWorker forever -> all later starts
        // queued behind it never ran -> black viewfinder with live UI until
        // process restart. Force retirement so the next start recovers.
        // Rawr 17U fork: the 17U often never reports the session closed on stop (leaving the app): every such stop
        // waited the whole 4 s, and coming straight back (gallery, home) showed a black viewfinder until then (Nov 29:
        // CAMERA_STOP_CLOSE_TIMEOUT on most pauses). The device close below ends the session anyway: wait 1.2 s.
        // debug.rawr.stop_close_ms (200-4000) to tune.
        if (!retireSessionLocked(lock, stopRetireTimeout(), "CAMERA_STOP")) {
            forceRetireSessionLocked(lock, "CAMERA_STOP");
        }
        lastRawrAeMs = 0;  // left the app: the light may be another one when it comes back (RawrAeSeed.h)
        teardownCameraResourcesLocked(lock);
    }

    // True when the lens changed (the camera restarts on it, or starts on it next).
    bool setLens(const std::string& value) {
        std::unique_lock<std::mutex> lock(mutex);
        if (lensId == value) return false;
        startLadder.resetGivenUp();

        const bool restart = active;
        if (!restart) {
            lensId = value;
            return true;
        }

        // Reject any late result from the retiring lens while its session drains.
        active = false;
        // A session that won't close (after a device error) is force-retired, as
        // a stop does: aborting here dropped the switch and left the old session
        // holding the camera until the stall watchdog fired.
        if (!retireSessionLocked(lock, std::chrono::seconds(3), "CAMERA_LENS_SWITCH")) {
            diag("CAMERA_LENS_SWITCH_FORCED from=" + lensId + " to=" + value + " reason=session_close_timeout");
            forceRetireSessionLocked(lock, "CAMERA_LENS_SWITCH");
        }

        // Session is now closed or force-retired. It is safe to release the remaining
        // old-camera resources and create an independent vendor-session context.
        teardownCameraResourcesLocked(lock);
        lensId = value;
        active = true;
        diag("CAMERA_LENS_SWITCH_RESTART lensId=" + lensId +
             " generation=" + std::to_string(deviceSession.generation()));
        startCovered = true;
        startLocked(lock);
        return true;
    }

    void publishProfileLocked() {
        control.capabilities.cameraProfileId = profile.id;
        control.capabilities.profileLenses.clear();
        for (const auto& lens : profile.lenses) control.capabilities.profileLenses.emplace_back(lens.lensId, lens.lensId);
    }

    // Replaces the lens profile. Restarts the camera only when the running
    // lens's route actually changed (or the lens is gone).
    // A profile the app sent could not be applied. The running profile stays; the reason goes to the log
    // and, through the control state, to the viewfinder, so the user is never left believing it took effect.
    void rejectProfile(const std::string& error) {
        std::lock_guard<std::mutex> lock(mutex);
        profileError = error.empty() ? "invalid lens profile" : error;
        diag("CAMERA_PROFILE_REJECTED error=" + profileError + " keeping=" + profile.id);
        CAME("CAMERA_PROFILE_REJECTED error=%s keeping=%s", profileError.c_str(), profile.id.c_str());
    }
    std::string profileError;  // guarded by mutex

    bool setProfile(CameraProfile next) {
        std::unique_lock<std::mutex> lock(mutex);
        if (!profileIdFromSetprop().empty()) {
            diag("CAMERA_PROFILE_USER_IGNORED reason=setprop_override profile=" + profile.id);
            return false;
        }
        const auto before = routeForLens(profile, lensId);
        startLadder.resetGivenUp();
        profileError.clear();
        profile = std::move(next);
        publishProfileLocked();
        auto after = routeForLens(profile, lensId);
        if (!after && !profile.lenses.empty()) after = profile.lenses.front();
        const bool routeChanged = !before || !after || describeRoute(*before) != describeRoute(*after);
        diag("CAMERA_PROFILE_APPLIED profile=" + profile.id + " lenses=" + std::to_string(profile.lenses.size()) +
             " lensId=" + lensId + " routeChanged=" + (routeChanged ? "true" : "false"));
        // One line per lens (logcat truncates long lines): enough to rebuild
        // the profile JSON from a diagnostics bundle or `adb logcat`.
        for (const auto& lens : profile.lenses) diag("CAMERA_PROFILE_LENS " + describeRoute(lens));
        if (!routeChanged || !active || !preferredCameraId.empty()) {
            releaseCadenceHoldLocked(lock);
            return true;
        }
        // X14U (Dec 2, aperture probe): routes that differ only in request-scope key values (the 1x's camera-0
        // apertures: f/1.63 / f/2.8 / f/4 send com.xiaomi.lens.aperture per request) change in place: the new keys go
        // on the repeating request, no new session. `adb shell setprop debug.rawr.aperture_live 0` restarts as before.
        // Dec 27: likewise the colour profile and the exposure limits (LiveRoute.h): Photo <-> Video on every lens but
        // the 1x without DCG. `adb shell setprop debug.rawr.profile_live 0` restarts as before.
        const bool keysOnly = before && after && systemProperty("debug.rawr.aperture_live") != "0" &&
                              sameExceptRequestKeys(*before, *after);
        const bool sameSession = keysOnly || (before && after && sessionRoute && !deviceSession.hasCaptureStream() &&
                                              systemProperty("debug.rawr.profile_live") != "0" &&
                                              runsOnSession(*before, *after, sessionRoute->stream,
                                                            deviceSession.rawStreams()));
        if (sameSession && deviceSession.hasSession() && deviceSession.request()) {
            const auto started = std::chrono::steady_clock::now();
            const bool updated = deviceSession.updateRequestKeys(after->vendorKeys, after->cameraId,
                                                                 [this](const std::string& m) { diag(m); });
            // rawr AE: the same request carries the new stop and an exposure scaled by (f_new / f_old)^2, so the
            // picture keeps its brightness instead of flashing until AE catches up; pairs solved from frames at the old
            // stop are ignored for a moment.
            const double fOld = requestApertureOf(*before), fNew = requestApertureOf(*after);
            if (updated && fNew > 0.0) sessionApertureF = fNew;  // X14U: the seed's f-number follows a live change
            if (updated) {
                const auto running = sessionRoute ? sessionRoute->stream : geometry::RawStreamOption{};
                sessionRoute = *after;
                sessionRoute->stream = running;
                if (!keysOnly) applyLiveRouteLocked();
            }
            // Dec 28: not with the stop unchanged (Photo <-> Video in place): the hold threw the solved pair away, no new
            // one came while the frame rate changed, and the camera's own AE ran for 0.1-0.2 s.
            if (updated && control.rawrAeActive && fOld > 0.0 && fNew > 0.0 && std::abs(fNew - fOld) > 0.005 &&
                control.rawrAeSensitivity > 0 && control.rawrAeExposureTimeNs > 0) {
                const double ratio = (fNew / fOld) * (fNew / fOld);
                const auto& caps = control.capabilities;
                const double wantIso = double(control.rawrAeSensitivity) * ratio;
                const int32_t iso = int32_t(std::clamp<double>(std::llround(wantIso), std::max(1, caps.sensitivityMin),
                                                               std::max(caps.sensitivityMin, caps.sensitivityMax)));
                const double rest = wantIso / double(iso);
                const int64_t shutter = std::clamp<int64_t>(int64_t(double(control.rawrAeExposureTimeNs) * rest),
                                                            std::max<int64_t>(1, caps.exposureTimeMinNs),
                                                            kViewfinderShutterMaxNs);
                diag("CAMERA_RAWR_AE_APERTURE f=" + std::to_string(fOld) + "->" + std::to_string(fNew) + " iso=" +
                     std::to_string(control.rawrAeSensitivity) + "->" + std::to_string(iso) + " shutterNs=" +
                     std::to_string(control.rawrAeExposureTimeNs) + "->" + std::to_string(shutter));
                control.rawrAeSensitivity = iso;
                control.rawrAeExposureTimeNs = shutter;
                lastRawrAeSensitivity = iso;
                lastRawrAeExposureNs = shutter;
                rawrAePending.store(0, std::memory_order_relaxed);
                rawrAeHoldUntilMs = monotonicMs() + 300;
            }
            const bool sent = updated && submitRepeatingLocked();
            diag(std::string("CAMERA_PROFILE_LIVE_KEYS applied=") + (sent ? "1" : "0") + " lensId=" + lensId +
                 " ms=" + std::to_string(std::chrono::duration_cast<std::chrono::milliseconds>(
                                             std::chrono::steady_clock::now() - started).count()));
            if (sent) {
                releaseCadenceHoldLocked(lock);
                return true;
            }
        }
        active = false;
        if (!retireSessionLocked(lock, std::chrono::seconds(3), "CAMERA_PROFILE_SWITCH")) {
            diag("CAMERA_PROFILE_SWITCH_FORCED reason=session_close_timeout");
            forceRetireSessionLocked(lock, "CAMERA_PROFILE_SWITCH");
        }
        teardownCameraResourcesLocked(lock);
        active = true;
        startLocked(lock);
        return true;
    }

    // The running session goes on with [sessionRoute]'s colour profile and exposure limits.
    void applyLiveRouteLocked() {
        deviceSession.updateColour(*sessionRoute, [this](const std::string& m) { diag(m); });
        auto& caps = control.capabilities;
        caps.wbDisplayCalibration = deviceSession.cameraContext()->color;
        const auto limits = deviceSession.initialControls(*sessionRoute).capabilities;
        const int32_t wantedIso = control.requestedExtendedSensitivity > 0 ? control.requestedExtendedSensitivity
                                                                          : control.requestedSensitivity;
        caps.extendedExposure = limits.extendedExposure;
        caps.sensitivityMax = limits.sensitivityMax;
        caps.exposureTimeMaxNs = limits.exposureTimeMaxNs;
        caps.maxFrameDurationNs = limits.maxFrameDurationNs;
        // As a restart does (startLocked): what the user set stays, within the new range.
        control.requestedExposureTimeNs =
            std::clamp(control.requestedExposureTimeNs, caps.exposureTimeMinNs, caps.exposureTimeMaxNs);
        control.requestedSensitivity = std::clamp(wantedIso, caps.sensitivityMin, caps.sensitivityMax);
        control.requestedExtendedSensitivity =
            wantedIso > caps.sensitivityMax ? std::min(wantedIso, extendedSensitivityMaxLocked()) : 0;
        diag("CAMERA_PROFILE_LIVE_ROUTE lensId=" + lensId + " dcp=" +
             (deviceSession.cameraContext()->dcpProfile ? "1" : "0") + " isoMax=" + std::to_string(caps.sensitivityMax) +
             " shutterMaxNs=" + std::to_string(caps.exposureTimeMaxNs));
    }

    std::optional<LensRoute> selectedRouteLocked() const {
        auto route = !preferredCameraId.empty() ? std::optional<LensRoute>(routeForCameraId(profile, preferredCameraId))
                                                : routeForLens(profile, lensId);
        // `adb shell setprop debug.rawr.raw_format raw10|raw16` forces the
        // stream format (largest size) to exercise both ingress paths.
        const std::string forcedFormat = systemProperty("debug.rawr.raw_format");
        if (route && (forcedFormat == "raw10" || forcedFormat == "raw16")) {
            route->preferredStream = {
                forcedFormat == "raw10" ? geometry::RawPixelFormat::Raw10 : geometry::RawPixelFormat::Raw16, 0, 0};
        }
        return route;
    }

    // Long frames are capped by the handheld shutter limit and the manual
    // gain range; Camera2 AE's own frames may go further with digital gain.
    static constexpr int64_t kLongFrameMaxNs = 66'666'667;  // OIS keeps 1/15 s sharp
    static constexpr double kMinLongFrameGainEv = 0.5;
    // Most a long frame can gain over a frame at (exposure, reported ISO),
    // in EV; nullopt when unknown (no session, unknown ISO coordinate).
    std::optional<double> longFrameRoomEvLocked(int64_t exposureTimeNs, int32_t reportedSensitivity) const {
        if (!deviceSession.hasSession() || !control.capabilities.manualExposureSupported || exposureTimeNs <= 0 ||
            reportedSensitivity <= 0)
            return std::nullopt;
        double sensitivity = reportedSensitivity;
        if (const auto ratio = results.sensitivityReportedPerRequest(); ratio && *ratio > 0.0)
            sensitivity /= *ratio;
        else if (deviceSession.sensorModeOverridden())
            return std::nullopt;
        const auto& caps = control.capabilities;
        const int64_t timeMax = std::max(caps.exposureTimeMinNs, std::min(exposureTimeNs, caps.exposureTimeMaxNs));
        const int64_t longTimeMax = std::max(timeMax, std::min(kLongFrameMaxNs, caps.exposureTimeMaxNs));
        const double isoMax = std::max(caps.sensitivityMin, caps.sensitivityMax);
        return std::log2(double(longTimeMax) * isoMax / (double(exposureTimeNs) * sensitivity));
    }
    // Long exposure in flight: tag, length, CLOCK_MONOTONIC ms the press was
    // submitted (the ring runs from here; -1 = none).
    bool fullSizeMoreExposures = false;
    uint64_t fullSizeCaptureSerial = 0;
    int64_t fullSizeLastExposureTimestamp = 0;
    std::atomic<uint64_t> longExposureTag{0};
    std::atomic<int64_t> longExposureNs{0};
    std::atomic<int64_t> longExposureStartMs{-1};
    // MONOTONIC ms the press was submitted; the ring runs from here so the
    // user holds still through the sensor-switch queue, not just the exposure.
    std::atomic<int64_t> longExposureSubmitMs{-1};
    // Predicted hold (queue + exposure + readout) the ring fills over. The
    // started callback can arrive a full exposure late (HAL reports at
    // readout), so the total starts as queue-estimate + exposure + readout and
    // is corrected to the true total once the sensor timestamp is known. The
    // ring never jumps backwards: only the denominator changes.
    std::atomic<int64_t> longExposureTotalMs{0};
    // EMA of submit-to-exposure-start (sensor switch + preview drain, ~0.6 s
    // at 15 fps on V2562); seeds the predicted total for the next capture.
    std::atomic<int64_t> longExposureQueueEstMs{600};
    // Tagged frames still to come before the cue ends (a full-size burst has several).
    std::atomic<int32_t> longExposureFramesLeft{0};
    // A burst's frames go to the ZSL ring through the preview submit, which
    // drops hidden frames: only a single long frame freezes the viewfinder.
    std::atomic<bool> longExposureHidesPreview{true};
    // Frames the long exposure submitted: only the first start samples the queue.
    std::atomic<int32_t> longExposureCount{0};
    // The cue ends when the sensor is done with the last tagged frame, not at
    // its result: vivo's 200 MP main-camera result comes ~4 s after the
    // exposure (HAL processing), and the user need not hold still for that.
    std::atomic<int32_t> longExposureStartsLeft{0};
    std::atomic<int64_t> longExposureEndMs{-1};
    static constexpr int64_t kReadoutMarginMs = 150;  // after the last frame's exposure
    // EMA of the gap a burst leaves between one frame's exposure end and the
    // next one's start, measured from sensor timestamps: ~20 ms on the
    // viewfinder stream, 1-2 s between 200 MP stills. [0] viewfinder stream,
    // [1] capture stream (full size).
    std::array<std::atomic<int64_t>, 2> longExposureGapEstMs{150, 150};
    // Exposure start of the burst's previous frame (MONOTONIC ms; -1 none).
    std::atomic<int64_t> longExposureLastStartMs{-1};
    std::atomic<int32_t> longExposureGapSlot{0};
    int64_t burstGapEstMs(bool photoStream) const {
        return longExposureGapEstMs[photoStream ? 1 : 0].load(std::memory_order_relaxed);
    }
    std::atomic<int> lastLongExposureHonored{-1};  // -1 none yet, 0 shortened, 1 honored
    std::chrono::steady_clock::time_point longExposureSubmitted{};
    static int64_t monotonicMs() {
        return std::chrono::duration_cast<std::chrono::milliseconds>(
                   std::chrono::steady_clock::now().time_since_epoch())
            .count();
    }
    // CLOCK_BOOTTIME (sensor/sensor-timestamp domain) for converting capture
    // timestamps to the MONOTONIC domain the UI renders.
    static int64_t bootMs() {
        struct timespec ts {};
        clock_gettime(CLOCK_BOOTTIME, &ts);
        return int64_t(ts.tv_sec) * 1000 + ts.tv_nsec / 1000000;
    }
    std::optional<NativeCameraController::LongExposure> deferredCaptureExposureLocked() const {
        if (!deviceSession.session() || !control.capabilities.manualExposureSupported) return std::nullopt;
        const auto& caps = control.capabilities;
        const int64_t shutter = std::clamp(control.requestedExposureTimeNs, caps.exposureTimeMinNs,
                                           std::max(caps.exposureTimeMinNs, caps.exposureTimeMaxNs));
        if (!deferredLongExposure(shutter)) return std::nullopt;
        const int32_t isoMin = std::max(1, caps.sensitivityMin);
        const int32_t isoMax = std::max(isoMin, caps.sensitivityMax);
        if (control.exposureMode == ExposureControlMode::Manual)
            return NativeCameraController::LongExposure{shutter,
                                                        std::clamp(control.requestedSensitivity, isoMin, isoMax)};
        // rawr S: the viewfinder runs the capped shutter at the solved
        // exposure; the capture keeps that exposure at the user's shutter.
        if (control.exposureMode == ExposureControlMode::ShutterPriority && control.rawrAeActive &&
            control.rawrAeExposureTimeNs > 0 && control.rawrAeSensitivity > 0) {
            const double product = double(control.rawrAeExposureTimeNs) * double(control.rawrAeSensitivity);
            const auto iso = int32_t(std::clamp<double>(std::llround(product / double(shutter)), isoMin, isoMax));
            return NativeCameraController::LongExposure{shutter, iso};
        }
        // X14U: device-AE shutter priority. The viewfinder runs the camera's AE at the capped shutter; the capture
        // keeps that exposure (shutter x ISO) at the user's shutter, like rawr S.
        if (control.exposureMode == ExposureControlMode::ShutterPriority && !control.rawrAeActive &&
            control.appliedExposureTimeNs.value_or(0) > 0 && control.appliedSensitivity.value_or(0) > 0) {
            const double product = double(*control.appliedExposureTimeNs) * double(*control.appliedSensitivity);
            const auto iso = int32_t(std::clamp<double>(std::llround(product / double(shutter)), isoMin, isoMax));
            return NativeCameraController::LongExposure{shutter, iso};
        }
        return std::nullopt;
    }
    std::optional<NativeCameraController::LongExposure> deferredCaptureExposure() const {
        std::lock_guard<std::mutex> lock(mutex);
        return deferredCaptureExposureLocked();
    }
    // Full-size stills of a capture-stream route at the viewfinder's exposure.
    bool captureFullSize(uint64_t requestId, uint32_t count, bool retainFocus, bool moreExposures) {
        std::unique_lock<std::mutex> lock(mutex);
        // Queue the whole burst as one sequence. Only an unrelated capture is
        // blocked while that sequence remains unresolved.
        if (requestId == 0 || count == 0 || count > capture::kMaxBurstFrames || fullSizeSequence.busy() || fullSizeSequence.failed() ||
            !deviceSession.hasCaptureStream())
            return false;
        const auto generation = deviceSession.generation();
        if (!fullSizeSequence.begin(generation, requestId)) return false;
        fullSizeMoreExposures = moreExposures;
        ++fullSizeCaptureSerial;
        fullSizeLastExposureTimestamp = 0;
        longExposureEndMs.store(-1, std::memory_order_relaxed);
        preparingFocus = true;
        retainFullSizeFocus = retainFocus;
        const auto valid = [&] {
            return !fullSizeSequence.failed() && generation == deviceSession.generation() && active;
        };
        const auto abandon = [&] {
            fullSizeSequence.abandonPreparation();
            fullSizeMoreExposures = false;
            fullSizeLastExposureTimestamp = 0;
            restoreViewfinderLocked();
            preparingFocus = false;
            fullSizeFocusDistance.reset();
            retainFullSizeFocus = false;
            captureChanged.notify_all();
            return false;
        };
        // Observe the existing preview AF. Shutter must not switch repeating
        // requests to MF, issue START/CANCEL, or refocus after the still.
        // Every request in the burst uses the same focus plan. Capture proceeds
        // without waiting for an AF scan or manual lens movement to settle.
        if (!valid()) return abandon();
        if (!fullSizeFocusDistance) {
            if (control.capabilities.manualFocusSupported) {
                // Dec 16 (user: 3x 50 MP softer than 12 MP in MF): in opMode 33011 the viewfinder reported 0.965 D
                // while MF asked 0.90 D, and the still drove the lens to 0.90 D, not where the framed view was. In MF
                // the still now takes the lens distance the viewfinder reports (falls back to the request).
                // adb debug.rawr.mf_still_requested 1 = the request, as before.
                if (control.focusMode == FocusControlMode::Manual)
                    fullSizeFocusDistance = control.appliedFocusDistance && !mfStillUsesRequested()
                                                ? *control.appliedFocusDistance
                                                : requestedFocusDiopters(control);
                else if (control.appliedFocusDistance)
                    fullSizeFocusDistance = *control.appliedFocusDistance;
            }
        }
        // Dec 16 test (with debug.rawr.af_still_hold 1, after Chev's 5x prelock): in continuous AF the viewfinder is
        // held at the still's distance first, and the shutter waits (debug.rawr.af_prelock_ms, default 600, 0 = no
        // wait) for a stationary lens reporting within 0.05 D, so the viewfinder and the still ask for one distance.
        if (prop01("debug.rawr.af_still_hold") && fullSizeFocusDistance && std::isfinite(*fullSizeFocusDistance) &&
            control.focusMode == FocusControlMode::Continuous && !control.tapAfActive &&
            control.capabilities.manualFocusSupported) {
            const float target = *fullSizeFocusDistance;
            control.viewfinderFocusHold = target;
            focusHoldFramesLeft = kFocusHoldFrames - kFocusHoldHiddenFrames;
            prelockActive = true;
            const bool sent = submitRepeatingLocked();
            const int64_t waitMs = std::clamp<int64_t>(propInt("debug.rawr.af_prelock_ms", 600), 0, 2500);
            const int64_t start = monotonicMs();
            int stable = 0;
            const auto epochTs = control.focusTimestampNs;
            auto lastTs = epochTs;
            while (waitMs > 0 && monotonicMs() - start < waitMs && valid()) {
                captureChanged.wait_for(lock, std::chrono::milliseconds(20));
                if (control.focusTimestampNs == lastTs) continue;
                lastTs = control.focusTimestampNs;
                const bool near = control.appliedFocusDistance &&
                                  std::fabs(*control.appliedFocusDistance - target) <= 0.05f;
                const bool still = control.lensState && *control.lensState == ACAMERA_LENS_STATE_STATIONARY;
                stable = (near && still) ? stable + 1 : 0;
                if (stable >= 2) break;
            }
            diag("CAMERA_AF_PRELOCK target=" + std::to_string(target) +
                 " observed=" + std::to_string(control.appliedFocusDistance.value_or(-1)) +
                 " lensState=" + std::to_string(int(control.lensState.value_or(255))) +
                 " stable=" + std::to_string(stable) + " waitedMs=" + std::to_string(monotonicMs() - start) +
                 " sent=" + (sent ? "1" : "0"));
            if (!valid()) return abandon();
        }
        // This copy belongs only to the still; preview controls remain untouched.
        auto stillControl = control;
        stillControl.viewfinderFocusHold.reset();  // the still uses its own focus plan
        stillControl.stillFocusDistance = fullSizeFocusDistance;
        diag("CAMERA_STILL_FOCUS tag=" + std::to_string(requestId) + " epoch=" + std::to_string(control.focusEpoch) +
             " mode=" + std::to_string(int(control.focusMode)) +
             " distance=" + std::to_string(fullSizeFocusDistance.value_or(0)) +
             " observed=" + std::to_string(control.appliedFocusDistance.value_or(-1)) +
             " timestampNs=" + std::to_string(control.focusTimestampNs) +
             " ageMs=" + std::to_string(monotonicMs() - control.focusObservedAtMs));
        preparingFocus = false;
        const auto pickExposure = [&] {
            CameraRequestPipeline::BracketExposure x{};
            // Past the viewfinder cap, the stills take the capture's own pair.
            if (const auto deferred = deferredCaptureExposureLocked()) {
                x = {deferred->exposureTimeNs, deferred->sensitivity};
            } else if (control.exposureMode == ExposureControlMode::Manual) {
                x = {control.requestedExposureTimeNs, control.requestedSensitivity};
            } else if (control.rawrAeActive && control.rawrAeExposureTimeNs > 0 && control.rawrAeSensitivity > 0) {
                x = {control.rawrAeExposureTimeNs, control.rawrAeSensitivity};
            } else if (control.appliedExposureTimeNs && control.appliedSensitivity) {
                x = {*control.appliedExposureTimeNs, *control.appliedSensitivity};
            }
            return x;
        };
        CameraRequestPipeline::BracketExposure e = pickExposure();
        // From Paulo's 17U fork (utalpt 0e30dafb, Dec 18): a full-size photo taken before the new lens's viewfinder
        // had reported an exposure was dropped silently (reason=no_exposure below). It waits for that exposure, up to
        // 2 s, and is dropped only if none comes.
        if (e.exposureTimeNs <= 0 || e.sensitivity <= 0) {
            const int64_t waitFrom = monotonicMs();
            while ((e.exposureTimeNs <= 0 || e.sensitivity <= 0) && monotonicMs() - waitFrom < 2000 && valid()) {
                captureChanged.wait_for(lock, std::chrono::milliseconds(40));
                e = pickExposure();
            }
            diag("CAMERA_FULL_SIZE_WAIT_EXPOSURE tag=" + std::to_string(requestId) +
                 " waitedMs=" + std::to_string(monotonicMs() - waitFrom) +
                 " found=" + std::to_string(e.exposureTimeNs > 0 && e.sensitivity > 0 ? 1 : 0));
            if (!valid()) return abandon();
        }
        // With levels the viewfinder's black floor confirms, the still takes that checked frame's exposure. Unconfirmed
        // or mismatched levels never cancel the still: it goes out with the normal exposure and the log says so, since
        // a full-size frame with a doubtful exposure is still evidence and a cancelled one is none.
        if (deviceSession.cameraContext()->guardStillExposure && control.exposureMode != ExposureControlMode::Manual) {
            const auto checked = stillExposureGuard.checked(generation, monotonicMs());
            const auto measured = checked ? StillExposureGuard::requestExposure(*checked,
                results.sensitivityReportedPerRequest().value_or(1.0),
                control.exposureMode == ExposureControlMode::ShutterPriority ? control.requestedExposureTimeNs : 0,
                control.exposureMode == ExposureControlMode::IsoPriority ? control.requestedSensitivity : 0)
                                          : std::nullopt;
            if (measured) {
                e = {measured->exposureTimeNs, measured->sensitivity};
                diag("CAMERA_STILL_EXPOSURE_CHECK timestampNs=" + std::to_string(checked->timestampNs) + " levels=consistent");
            } else {
                diag("CAMERA_STILL_EXPOSURE_CHECK levels=unverified tag=" + std::to_string(requestId) +
                     " exposure=normal " + stillExposureGuard.describe(generation, monotonicMs()));
            }
        }
        if (e.exposureTimeNs <= 0 || e.sensitivity <= 0) {
            diag("CAMERA_FULL_SIZE_SUBMIT sent=0 reason=no_exposure tag=" + std::to_string(requestId));
            return abandon();
        }
        // X14U 50 MP with Rawr's own RAW viewfinder (Dec 15, opMode 33011): the stills keep the viewfinder's
        // exposure. The full-size mode caps ISO (1x 800, 0.5x / 3x 400) and the IMX858's full-size readout is ~0.5 EV
        // less sensitive, so the ISO it can't give goes into a longer shutter, up to 1/15 s (or the view's own
        // shutter when that's longer). Past that the photo comes out darker (logged). Not for Manual exposure, a
        // carried 50 MP shot (already pinned with the gain) or a camera-processed viewfinder.
        if (control.exposureMode != ExposureControlMode::Manual && !shotHandover().carrying() &&
            !deviceSession.companionViewfinderActive()) {
            const auto& camId = control.capabilities.cameraId;
            const int32_t cap = ShotHandover::fullSizeIsoCap(camId);
            const double wantedIso = double(e.sensitivity) * ShotHandover::fullSizeGain(camId);
            if (cap > 0 && wantedIso > cap) {
                constexpr int64_t kHandheldMaxNs = 66'666'666;  // 1/15 s
                const int64_t limit = std::max(e.exposureTimeNs, kHandheldMaxNs);
                const int64_t wantedNs = int64_t(std::llround(double(e.exposureTimeNs) * wantedIso / cap));
                const int64_t ns = std::min(wantedNs, limit);
                const double shortEv = wantedNs > ns ? std::log2(double(wantedNs) / double(ns)) : 0.0;
                diag("CAMERA_FULL_SIZE_ISO_CAP tag=" + std::to_string(requestId) + " cap=" + std::to_string(cap) +
                     " viewIso=" + std::to_string(e.sensitivity) + " viewNs=" + std::to_string(e.exposureTimeNs) +
                     " shotNs=" + std::to_string(ns) + " darkerEv=" + std::to_string(shortEv));
                e = {ns, cap};
            } else if (cap > 0 && wantedIso > e.sensitivity) {
                e.sensitivity = int32_t(std::lround(wantedIso));
            }
        }
        // The HAL keeps its last full-size/binned choice until a decision frame
        // (see CameraDeviceSession::repeatFullSizeDecision): repeat it until
        // one is in, then nothing repeats until the stills are in. A missing
        // result still takes the still: a binned answer is caught when the
        // frame comes in.
        if (deviceSession.hasFullSizeDecision()) {
            fullSizeDecision = FullSizeDecision::Waiting;
            const bool decisionSent = deviceSession.repeatFullSizeDecision(
                requests, control, metadata::kFullSizeDecisionRequestId,
                [this](const std::string& line) { diag(line); });
            fullSizeDecisionRepeating = decisionSent;
            const bool answered =
                decisionSent && captureChanged.wait_for(lock, std::chrono::milliseconds(2000), [&] {
                    return !valid() || fullSizeDecision != FullSizeDecision::Waiting;
                });
            diag("CAMERA_FULL_SIZE_DECISION tag=" + std::to_string(requestId) +
                 " sent=" + std::to_string(decisionSent ? 1 : 0) +
                 " result=" + (fullSizeDecision == FullSizeDecision::Seen     ? "seen"
                               : fullSizeDecision == FullSizeDecision::Failed ? "failed"
                               : answered                                     ? "invalid"
                                                                              : "timeout"));
            fullSizeDecision = FullSizeDecision::None;
            if (!valid()) return abandon();
            if (fullSizeDecisionRepeating) (void)deviceSession.stopRepeating([this](const std::string& line) { diag(line); });
        }
        if (deviceSession.stopViewfinderForPhotos() && !fullSizeDecisionRepeating) {
            if (!deviceSession.stopRepeating([this](const std::string& line) { diag(line); })) return abandon();
            fullSizeDecisionRepeating = true;  // Existing completion/abandon path restores the viewfinder.
        }
        const std::vector<CameraRequestPipeline::BracketExposure> exposures(count, e);
        // The ring runs from the press over queue + exposure + readout: the
        // started callback can arrive a full exposure late, so waiting for it
        // would show a spinner through the whole exposure and flash the ring.
        const int64_t submitMs = monotonicMs();
        longExposureTag.store(requestId, std::memory_order_relaxed);
        longExposureNs.store(e.exposureTimeNs, std::memory_order_relaxed);
        longExposureFramesLeft.store(int32_t(count), std::memory_order_relaxed);
        longExposureStartsLeft.store(int32_t(count), std::memory_order_relaxed);
        longExposureCount.store(int32_t(count), std::memory_order_relaxed);
        longExposureLastStartMs.store(-1, std::memory_order_relaxed);
        longExposureHidesPreview.store(true, std::memory_order_relaxed);
        longExposureGapSlot.store(1, std::memory_order_relaxed);
        longExposureEndMs.store(-1, std::memory_order_relaxed);
        longExposureSubmitMs.store(submitMs, std::memory_order_relaxed);
        longExposureStartMs.store(submitMs, std::memory_order_relaxed);
        longExposureTotalMs.store(
            longExposureQueueEstMs.load(std::memory_order_relaxed) + int64_t(count) * (e.exposureTimeNs / 1000000) +
                int64_t(count - 1) * burstGapEstMs(true) + kReadoutMarginMs,
            std::memory_order_relaxed);
        longExposureSubmitted = std::chrono::steady_clock::now();
        // The still queues behind the in-flight preview requests (~0.6 s at
        // 15 fps on V2562). abortCaptures would skip them, but the camera then
        // hands out new buffers, which the RAW import and descriptor caches
        // can't absorb shot after shot.
        const bool sent = deviceSession.captureFullSize(requests, stillControl, exposures, requestId,
                                                        [this](const std::string& line) { diag(line); });
        if (!sent) {
            longExposureTag.store(0, std::memory_order_relaxed);
            longExposureStartMs.store(-1, std::memory_order_relaxed);
            longExposureSubmitMs.store(-1, std::memory_order_relaxed);
            abandon();
        } else {
            fullSizeSequence.submitted(requests.lastCaptureSequence(), monotonicMs(), e.exposureTimeNs, count);
        }
        diag("CAMERA_FULL_SIZE_SUBMIT sent=" + std::to_string(sent ? 1 : 0) + " tag=" + std::to_string(requestId) +
             " count=" + std::to_string(count) + " exposureNs=" + std::to_string(e.exposureTimeNs) +
             " iso=" + std::to_string(e.sensitivity));
        return sent;
    }
    bool waitFullSizeIdle(int64_t timeoutMs) {
        std::unique_lock<std::mutex> lock(mutex);
        return captureChanged.wait_for(lock, std::chrono::milliseconds(timeoutMs), [&] {
            return !fullSizeSequence.busy() || fullSizeSequence.failed();
        }) && !fullSizeSequence.failed();
    }
    bool hasFullSizeCapture() const {
        std::lock_guard<std::mutex> lock(mutex);
        return deviceSession.hasCaptureStream();
    }

    bool captureLongExposure(uint64_t requestId, NativeCameraController::LongExposure* submitted, uint32_t count) {
        std::lock_guard<std::mutex> lock(mutex);
        const auto pair = deferredCaptureExposureLocked();
        if (!pair || requestId == 0 || count == 0 || count > capture::kMaxBurstFrames || !deviceSession.request())
            return false;
        longExposureTag.store(requestId, std::memory_order_relaxed);
        longExposureNs.store(pair->exposureTimeNs, std::memory_order_relaxed);
        longExposureFramesLeft.store(int32_t(count), std::memory_order_relaxed);
        longExposureStartsLeft.store(int32_t(count), std::memory_order_relaxed);
        longExposureCount.store(int32_t(count), std::memory_order_relaxed);
        longExposureLastStartMs.store(-1, std::memory_order_relaxed);
        longExposureHidesPreview.store(count == 1, std::memory_order_relaxed);
        longExposureGapSlot.store(0, std::memory_order_relaxed);
        longExposureEndMs.store(-1, std::memory_order_relaxed);
        // Ring runs from the press (see captureFullSize): the started callback
        // can arrive a full exposure late.
        const int64_t submitMs = monotonicMs();
        longExposureSubmitMs.store(submitMs, std::memory_order_relaxed);
        longExposureStartMs.store(submitMs, std::memory_order_relaxed);
        longExposureTotalMs.store(
            longExposureQueueEstMs.load(std::memory_order_relaxed) +
                int64_t(count) * (pair->exposureTimeNs / 1000000) + int64_t(count - 1) * burstGapEstMs(false) +
                kReadoutMarginMs,
            std::memory_order_relaxed);
        longExposureSubmitted = std::chrono::steady_clock::now();
        const std::vector<CameraRequestPipeline::BracketExposure> exposures(
            count, CameraRequestPipeline::BracketExposure{pair->exposureTimeNs, pair->sensitivity});
        const bool sent = requests.captureBracket(deviceSession.session(), deviceSession.request(), control, exposures, requestId);
        diag("CAMERA_LONG_EXPOSURE_SUBMIT sent=" + std::to_string(sent ? 1 : 0) + " tag=" + std::to_string(requestId) +
             " count=" + std::to_string(count) +
             " exposureNs=" + std::to_string(pair->exposureTimeNs) + " iso=" + std::to_string(pair->sensitivity) +
             " advertisedMaxNs=" + std::to_string(control.capabilities.advertisedExposureTimeMaxNs));
        if (!sent) {
            longExposureTag.store(0, std::memory_order_relaxed);
            longExposureStartMs.store(-1, std::memory_order_relaxed);
            longExposureSubmitMs.store(-1, std::memory_order_relaxed);
            return false;
        }
        if (submitted) *submitted = *pair;
        return true;
    }
    // ---- X14U flash (Dec 5) ----
    uint8_t flashModeWanted = 0;
    // The photo is the frame the flash lit (Dec 5 test: the tagged frame was often not the lit one). From the still's
    // submit until [flashFrameDeadline], the first result with FLASH_STATE fired / partial takes the photo's tag, and
    // the tagged frame itself, if unlit, loses it; past the deadline the tagged frame stands.
    std::atomic<uint64_t> flashFrameTag{0};
    std::chrono::steady_clock::time_point flashFrameDeadline{};
    void armFlashFrameLocked(uint64_t tag, int64_t exposureNs) {
        flashFrameDeadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(1500 + exposureNs / 1'000'000);
        flashFrameTag.store(tag, std::memory_order_relaxed);
    }
    std::atomic<int32_t> lastAeState{-1};
    void setFlashMode(int mode) {
        std::lock_guard<std::mutex> lock(mutex);
        const auto m = uint8_t(std::clamp(mode, 0, 3));
        if (m == flashModeWanted) return;
        flashModeWanted = m;
        diag("CAMERA_FLASH_MODE mode=" + std::to_string(m) + " available=" +
             std::to_string(deviceSession.cameraContext() ? int(deviceSession.cameraContext()->flashInfoAvailable) : -1));
        submitRepeatingLocked();
    }
    // A flash still is under way: from the precapture until the lit frame has arrived (or the wait gave up).
    bool flashHoldsTapLocked() const {
        return control.flashSequence || flashFrameTag.load(std::memory_order_relaxed) != 0;
    }
    // A still will fire the flash (auto / on, on a lens with one, outside video).
    bool flashStillArmed() const {
        std::lock_guard<std::mutex> lock(mutex);
        return (control.flashMode == 1 || control.flashMode == 2) && !control.videoMode && deviceSession.session() != nullptr;
    }
    // The flash still, tagged requestId. M: one AE-off frame at the user's shutter / ISO with FLASH_MODE_SINGLE (full
    // power). Otherwise the camera's AE flash: a precapture trigger (the pre-flash meters), wait for AE to settle
    // (up to 1.5 s), then a still-intent copy of the repeating request; the camera sets the exposure and fires.
    // Runs on the capture worker; the lock is not held across the wait.
    bool captureFlash(uint64_t requestId) {
        bool manual = false;
        {
            std::lock_guard<std::mutex> lock(mutex);
            if (!deviceSession.session() || !deviceSession.request() || requestId == 0) return false;
            manual = control.exposureMode == ExposureControlMode::Manual;
            if (manual) {
                const auto& caps = control.capabilities;
                const int64_t shutter = std::clamp(control.requestedExposureTimeNs, caps.exposureTimeMinNs,
                                                   std::max(caps.exposureTimeMinNs, caps.exposureTimeMaxNs));
                const int32_t isoMin = std::max(1, caps.sensitivityMin);
                const int32_t iso = std::clamp(control.requestedSensitivity, isoMin, std::max(isoMin, caps.sensitivityMax));
                const std::vector<CameraRequestPipeline::BracketExposure> exposures{{shutter, iso}};
                const bool sent = requests.captureBracket(deviceSession.session(), deviceSession.request(), control,
                    exposures, requestId, [](CameraRequest* r) {
                        const uint8_t single = ACAMERA_FLASH_MODE_SINGLE;
                        const uint8_t intent = ACAMERA_CONTROL_CAPTURE_INTENT_STILL_CAPTURE;
                        (void)r->setU8(ACAMERA_CONTROL_CAPTURE_INTENT, 1, &intent);
                        return r->setU8(ACAMERA_FLASH_MODE, 1, &single) == ACAMERA_OK;
                    });
                if (sent) armFlashFrameLocked(requestId, shutter);
                diag("CAMERA_FLASH_STILL manual=1 sent=" + std::to_string(sent ? 1 : 0) + " tag=" +
                     std::to_string(requestId) + " shutterNs=" + std::to_string(shutter) + " iso=" + std::to_string(iso));
                return sent;
            }
            // The camera's flash AE on the repeating request for this press only (restored after the still).
            control.flashSequence = true;
            submitRepeatingLocked();
            lastAeState.store(-2, std::memory_order_relaxed);
            const bool trig = requests.captureOneShot(deviceSession.session(), deviceSession.request(), control, 0,
                [](CameraRequest* r) {
                    const uint8_t start = ACAMERA_CONTROL_AE_PRECAPTURE_TRIGGER_START;
                    return r->setU8(ACAMERA_CONTROL_AE_PRECAPTURE_TRIGGER, 1, &start) == ACAMERA_OK;
                }, "flash_precapture");
            if (!trig) diag("CAMERA_FLASH_PRECAPTURE_FAILED tag=" + std::to_string(requestId));
        }
        // AE through its precapture (the pre-flash): PRECAPTURE, then CONVERGED / FLASH_REQUIRED. Dec 5 log: AE sat at
        // FLASH_REQUIRED before the pre-flash, the old 0.4 s shortcut sent the still mid-pre-flash and a pre-flash frame
        // (ambient exposure, LED on) became the photo, overexposed. Now: wait to see PRECAPTURE and its end; without
        // PRECAPTURE by 1.2 s, go anyway; at most 2.5 s.
        const auto start = std::chrono::steady_clock::now();
        bool sawPrecapture = false;
        int32_t state = -1;
        while (std::chrono::steady_clock::now() - start < std::chrono::milliseconds(2500)) {
            state = lastAeState.load(std::memory_order_relaxed);
            if (state == ACAMERA_CONTROL_AE_STATE_PRECAPTURE) sawPrecapture = true;
            const bool settled = state == ACAMERA_CONTROL_AE_STATE_CONVERGED ||
                                 state == ACAMERA_CONTROL_AE_STATE_FLASH_REQUIRED ||
                                 state == ACAMERA_CONTROL_AE_STATE_LOCKED;
            if (settled && (sawPrecapture || std::chrono::steady_clock::now() - start > std::chrono::milliseconds(1200)))
                break;
            std::this_thread::sleep_for(std::chrono::milliseconds(10));
        }
        const auto waitedMs = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - start).count();
        std::lock_guard<std::mutex> lock(mutex);
        if (!deviceSession.session() || !deviceSession.request()) {
            control.flashSequence = false;
            return false;
        }
        const bool sent = requests.captureOneShot(deviceSession.session(), deviceSession.request(), control, requestId,
            [](CameraRequest* r) {
                const uint8_t intent = ACAMERA_CONTROL_CAPTURE_INTENT_STILL_CAPTURE;
                return r->setU8(ACAMERA_CONTROL_CAPTURE_INTENT, 1, &intent) == ACAMERA_OK;
            }, "flash_still");
        // Back to plain AE for the viewfinder once the still is queued (it carries its own flash AE mode).
        control.flashSequence = false;
        submitRepeatingLocked();
        if (sent) armFlashFrameLocked(requestId, 0);
        diag("CAMERA_FLASH_STILL manual=0 sent=" + std::to_string(sent ? 1 : 0) + " tag=" + std::to_string(requestId) +
             " mode=" + std::to_string(int(control.flashMode)) + " aeState=" + std::to_string(state) +
             " sawPrecapture=" + std::to_string(sawPrecapture ? 1 : 0) + " waitedMs=" + std::to_string(waitedMs));
        return sent;
    }
    // X14U exposure bracket (Dec 13): the (shutter, ISO) the next still takes as its own one-shot frame, whatever the
    // viewfinder runs; taken (cleared) by the still request. Request coordinate, clamped to the lens's limits.
    std::optional<NativeCameraController::LongExposure> stillExposureOverride;
    void setStillExposureOverride(int64_t exposureTimeNs, int32_t sensitivity) {
        std::lock_guard<std::mutex> lock(mutex);
        if (exposureTimeNs <= 0 || sensitivity <= 0) {
            stillExposureOverride.reset();
            return;
        }
        const auto& caps = control.capabilities;
        const int64_t shutter = std::clamp(exposureTimeNs, caps.exposureTimeMinNs,
                                           std::max(caps.exposureTimeMinNs, caps.exposureTimeMaxNs));
        const int32_t isoMin = std::max(1, caps.sensitivityMin);
        const int32_t iso = std::clamp(sensitivity, isoMin, std::max(isoMin, caps.sensitivityMax));
        stillExposureOverride = NativeCameraController::LongExposure{shutter, iso};
        diag("CAMERA_BRACKET_EXPOSURE_SET asked=" + std::to_string(exposureTimeNs) + "ns@" + std::to_string(sensitivity) +
             " set=" + std::to_string(shutter) + "ns@" + std::to_string(iso));
    }
    // X14U bracket set (Dec 13): the viewfinder on a short frame with the meter's light (the same shutter x ISO
    // product where ISO allows, so its brightness and the render's gain don't move); 0 = back to normal.
    void setBracketViewfinder(int64_t meterExposureNs, int32_t meterSensitivity) {
        std::lock_guard<std::mutex> lock(mutex);
        if (meterExposureNs <= 0 || meterSensitivity <= 0) {
            if (control.viewfinderHoldExposureNs == 0) return;
            control.viewfinderHoldExposureNs = 0;
            control.viewfinderHoldSensitivity = 0;
            diag("CAMERA_VIEWFINDER_HOLD off");
            submitRepeatingLocked();
            return;
        }
        const auto& caps = control.capabilities;
        constexpr int64_t kShortNs = 33'000'000;
        const int32_t isoMin = std::max(1, caps.sensitivityMin);
        const int32_t isoMax = std::max(isoMin, caps.sensitivityMax);
        const double light = double(meterExposureNs) * double(meterSensitivity);
        // Shortest shutter (down to 1/30 s) whose ISO stays within the lens's range.
        int64_t shutter = std::max(std::min(meterExposureNs, kShortNs), int64_t(std::ceil(light / double(isoMax))));
        shutter = std::clamp(shutter, caps.exposureTimeMinNs, std::max(caps.exposureTimeMinNs, caps.exposureTimeMaxNs));
        const int32_t iso = std::clamp(int32_t(std::lround(light / double(shutter))), isoMin, isoMax);
        control.viewfinderHoldExposureNs = shutter;
        control.viewfinderHoldSensitivity = iso;
        diag("CAMERA_VIEWFINDER_HOLD meter=" + std::to_string(meterExposureNs) + "ns@" + std::to_string(meterSensitivity) +
             " hold=" + std::to_string(shutter) + "ns@" + std::to_string(iso));
        submitRepeatingLocked();
    }
    std::optional<NativeCameraController::LongExposure> takeStillExposureOverride() {
        std::lock_guard<std::mutex> lock(mutex);
        auto out = stillExposureOverride;
        stillExposureOverride.reset();
        return out;
    }
    // One AE-off frame at [e], tagged requestId, that keeps its own exposure in the JPEG. Unlike captureLongExposure
    // it leaves the long-exposure ring and the viewfinder alone (the frames are short).
    // X14U bracket set as one burst (Dec 14, user: faster sets): between begin and submit, each frame's still is
    // only queued here; submit sends them all in one capture(), so the frames follow each other on the sensor
    // instead of one still's full round trip each. debug.rawr.bracket_burst=0: one by one, as before.
    std::vector<std::pair<uint64_t, NativeCameraController::LongExposure>> bracketPending;
    bool bracketCollecting = false;
    int64_t bracketSetWaitMs = 0;
    bool beginBracketBurst(int64_t setExposureNs) {
        std::lock_guard<std::mutex> lock(mutex);
        char text[PROP_VALUE_MAX] = {};
        if (__system_property_get("debug.rawr.bracket_burst", text) > 0 && text[0] == '0') {
            diag("CAMERA_BRACKET_BURST off=switch");
            return false;
        }
        bracketPending.clear();
        bracketCollecting = true;
        bracketSetWaitMs = std::max<int64_t>(0, setExposureNs / 1'000'000);
        diag("CAMERA_BRACKET_BURST begin setMs=" + std::to_string(bracketSetWaitMs));
        return true;
    }
    // Extra wait for a still queued in the burst: its frame comes after the whole set has been queued.
    int64_t bracketBurstWaitMs() const {
        std::lock_guard<std::mutex> lock(mutex);
        return bracketCollecting ? bracketSetWaitMs + 2000 : 0;
    }
    // Sends the queued frames; the ids of stills that won't get a frame (nothing sent) go to `failed`.
    int submitBracketBurst(std::vector<uint64_t>& failed) {
        std::lock_guard<std::mutex> lock(mutex);
        const bool was = bracketCollecting;
        bracketCollecting = false;
        if (!was || bracketPending.empty()) {
            bracketPending.clear();
            return 0;
        }
        std::vector<CameraRequestPipeline::BracketExposure> exposures;
        std::vector<uint64_t> tags;
        for (const auto& [id, e] : bracketPending) {
            exposures.push_back({e.exposureTimeNs, e.sensitivity});
            tags.push_back(id);
        }
        bracketPending.clear();
        const bool sent = deviceSession.session() && deviceSession.request() &&
                          requests.captureBracketTagged(deviceSession.session(), deviceSession.request(), control,
                                                        exposures, tags);
        diag("CAMERA_BRACKET_BURST submit sent=" + std::to_string(sent ? 1 : 0) + " frames=" +
             std::to_string(tags.size()));
        if (!sent) {
            failed = tags;
            return -1;
        }
        return int(tags.size());
    }
    bool captureBracketStill(uint64_t requestId, NativeCameraController::LongExposure e) {
        std::lock_guard<std::mutex> lock(mutex);
        if (requestId == 0 || !deviceSession.session() || !deviceSession.request() || e.exposureTimeNs <= 0 ||
            e.sensitivity <= 0)
            return false;
        if (bracketCollecting) {
            bracketPending.emplace_back(requestId, e);
            diag("CAMERA_BRACKET_QUEUED tag=" + std::to_string(requestId) + " exposureNs=" +
                 std::to_string(e.exposureTimeNs) + " iso=" + std::to_string(e.sensitivity) + " n=" +
                 std::to_string(bracketPending.size()));
            return true;
        }
        const std::vector<CameraRequestPipeline::BracketExposure> exposures{{e.exposureTimeNs, e.sensitivity}};
        const bool sent = requests.captureBracket(deviceSession.session(), deviceSession.request(), control, exposures,
                                                  requestId, {}, /*keepsOwnExposure=*/true);
        diag("CAMERA_BRACKET_STILL_SUBMIT sent=" + std::to_string(sent ? 1 : 0) + " tag=" + std::to_string(requestId) +
             " exposureNs=" + std::to_string(e.exposureTimeNs) + " iso=" + std::to_string(e.sensitivity));
        return sent;
    }
    // X14U Night (Dec 4): stop early. Drops the long frames still exposing / queued and restarts the viewfinder.
    bool abortLongExposure() {
        std::lock_guard<std::mutex> lock(mutex);
        const uint64_t tag = longExposureTag.load(std::memory_order_relaxed);
        if (tag == 0 || !deviceSession.session()) return false;
        const int status = deviceSession.session()->abortCaptures();
        longExposureTag.store(0, std::memory_order_relaxed);
        longExposureFramesLeft.store(0, std::memory_order_relaxed);
        longExposureStartMs.store(-1, std::memory_order_relaxed);
        longExposureSubmitMs.store(-1, std::memory_order_relaxed);
        const bool resumed = submitRepeatingLocked();
        diag("CAMERA_LONG_EXPOSURE_ABORT tag=" + std::to_string(tag) + " status=" + std::to_string(status) +
             " repeating=" + std::to_string(resumed ? 1 : 0));
        return status == 0;
    }
    bool captureRextureLongFrames(uint64_t requestId, const metadata::FrameMetadataSnapshot& base, uint32_t count) {
        std::lock_guard<std::mutex> lock(mutex);
        const auto& context = deviceSession.cameraContext();
        const auto& caps = control.capabilities;
        if (!requestId || count == 0u || count > capture::multiframe::kMaxRextureLongFrames ||
            !active || control.videoMode || !deviceSession.session() || !deviceSession.request() ||
            deviceSession.hasCaptureStream() || !caps.manualExposureSupported || !context || !base.cameraContext ||
            context->cameraContextGeneration != base.cameraContext->cameraContextGeneration ||
            base.exposureTimeNs <= 0 || base.sensitivity <= 0)
            return false;
        const auto ceiling = std::min(kLongFrameMaxNs, caps.exposureTimeMaxNs);
        const double target = std::min(double(ceiling), 4.0 * double(base.exposureTimeNs));
        if (target < double(caps.exposureTimeMinNs) ||
            target < capture::multiframe::kRextureLongFrameMinRatio * double(base.exposureTimeNs))
            return false;

        auto requestIso = base.aeMode == ACAMERA_CONTROL_AE_MODE_OFF ? base.requestedSensitivity : std::nullopt;
        if (!requestIso) {
            const auto ratio = results.sensitivityReportedPerRequest();
            if (!ratio && deviceSession.sensorModeOverridden()) return false;
            const double iso = double(base.sensitivity) / ratio.value_or(1.0);
            if (!std::isfinite(iso) || iso < 1.0 || iso > double(caps.sensitivityMax) + 0.5) return false;
            requestIso = static_cast<int32_t>(std::lround(iso));
        }
        if (*requestIso < caps.sensitivityMin || *requestIso > caps.sensitivityMax) return false;
        const int64_t shutter = static_cast<int64_t>(target);
        const std::vector<CameraRequestPipeline::BracketExposure> exposures(count, {shutter, *requestIso});
        const bool sent = requests.captureBracket(deviceSession.session(), deviceSession.request(), control, exposures, requestId);
        diag("CAMERA_REXTURE_LONG_FRAME sent=" + std::to_string(sent ? 1 : 0) + " tag=" + std::to_string(requestId) +
             " count=" + std::to_string(count) + " exposureNs=" + std::to_string(shutter) + " iso=" + std::to_string(*requestIso));
        return sent;
    }
    std::optional<double> longFrameRoomEv() const {
        std::lock_guard<std::mutex> lock(mutex);
        if (!control.appliedExposureTimeNs || !control.appliedSensitivity) return std::nullopt;
        return longFrameRoomEvLocked(*control.appliedExposureTimeNs, *control.appliedSensitivity);
    }

    // Calibration is part of lens startup, before any preview is published.
    SensitivityProbeStartup sensitivityStartup;
    // Reported/requested ISO ratios already measured, per camera, lens,
    // profile and the exact session keys applied: the ratio belongs to the
    // sensor mode those keys select, so editing a key value re-probes. A
    // device constant otherwise: later sessions skip the probe.
    std::map<std::string, double> sensitivityRatioCache;
    std::string sensitivityCacheKeyLocked() const {
        const auto& context = deviceSession.cameraContext();
        if (!context || !deviceSession.sensorModeOverridden()) return {};
        std::string key = context->cameraId + "/" + context->lensId + "/" + profile.id;
        if (const auto route = selectedRouteLocked()) {
            std::ostringstream keys;
            keys.precision(17);
            for (const auto& setting : route->vendorKeys) {
                if (!setting.enabled || !keyAppliesIn(setting.scope, CameraKeySetting::Scope::Session)) continue;
                keys << '|' << setting.tag << '=';
                for (std::size_t i = 0; i < setting.values.size(); ++i) keys << (i ? "," : "") << setting.values[i];
            }
            key += keys.str();
        }
        return key;
    }
    // Saved across launches so the probe runs once per camera, ever.
    std::string sensitivityStorePath;
    void loadSensitivityStoreLocked() {
        std::ifstream in(sensitivityStorePath);
        std::string key;
        double ratio = 0.0;
        while (in >> std::quoted(key) >> ratio)
            if (std::isfinite(ratio) && ratio > 0.0) sensitivityRatioCache[key] = ratio;
    }
    void saveSensitivityStoreLocked() const {
        if (sensitivityStorePath.empty()) return;
        const std::string temp = sensitivityStorePath + ".tmp";
        {
            std::ofstream out(temp, std::ios::trunc);
            out.precision(9);
            for (const auto& [key, ratio] : sensitivityRatioCache) out << std::quoted(key) << ' ' << ratio << '\n';
            if (!out) return;
        }
        std::rename(temp.c_str(), sensitivityStorePath.c_str());
    }
    // Seeds this session from the cache, or records a fresh measurement.
    void syncSensitivityCacheLocked() {
        const std::string key = sensitivityCacheKeyLocked();
        if (key.empty()) return;
        if (const auto measured = results.sensitivityReportedPerRequest()) {
            auto& cached = sensitivityRatioCache[key];
            if (std::abs(cached - *measured) > 1e-6) {
                cached = *measured;
                saveSensitivityStoreLocked();
            }
        } else if (const auto it = sensitivityRatioCache.find(key); it != sensitivityRatioCache.end()) {
            results.seedSensitivityRatio(it->second);
            diag("CAMERA_SENSITIVITY_RATIO_CACHED ratio=" + std::to_string(it->second));
        }
    }
    bool sensitivityProbeEligibleLocked() const {
        // rawr AE needs the coordinate too: it refuses to run without it.
        return rawrAeConfig.enabled && deviceSession.sensorModeOverridden() &&
               control.capabilities.manualExposureSupported && !control.videoMode && control.recordingFps <= 0;
    }
    bool probeSensitivityCoordinateLocked() {
        if (!control.appliedExposureTimeNs || *control.appliedExposureTimeNs <= 0) return false;
        const int64_t exposure =
            std::clamp(*control.appliedExposureTimeNs, control.capabilities.exposureTimeMinNs,
                       std::max(control.capabilities.exposureTimeMinNs, control.capabilities.exposureTimeMaxNs));
        const auto& caps = control.capabilities;
        // Geometric midpoint avoids the manual endpoints that can be clamped.
        const int32_t probeIso = static_cast<int32_t>(std::llround(
            std::sqrt(double(std::max(1, caps.sensitivityMin)) * double(std::max(1, caps.advertisedSensitivityMax)))));
        const bool sent = requests.captureBracket(deviceSession.session(), deviceSession.request(), control,
                                                  {{exposure, probeIso}}, metadata::kSensitivityProbeRequestId);
        diag(std::string("CAMERA_SENSITIVITY_PROBE sent=") + (sent ? "1" : "0") + " exposureNs=" +
             std::to_string(exposure) + " iso=" + std::to_string(probeIso));
        return sent;
    }

    void restartForSensitivityCalibrationLocked(std::unique_lock<std::mutex>& lock) {
        syncSensitivityCacheLocked();
        if (!active || starting || !sensitivityStartup.finished() || !sensitivityProbeEligibleLocked() ||
            results.sensitivityReportedPerRequest()) return;
        // Enabling bracket mode after preview appeared must use a new startup,
        // never insert a calibration flash into the running viewfinder.
        active = false;
        if (!retireSessionLocked(lock, kStopRetireTimeout, "CAMERA_CALIBRATION_RESTART")) {
            forceRetireSessionLocked(lock, "CAMERA_CALIBRATION_RESTART");
        }
        teardownCameraResourcesLocked(lock);
        active = true;
        startLocked(lock);
    }

    bool submitRepeatingLocked() {
        if (cadenceHoldUntilMs != 0) return true;  // sent by releaseCadenceHoldLocked, or by the session that starts
        if (fullSizeSequence.failed() || (fullSizeSequence.busy() && !preparingFocus)) return false;
        // X14U flash: the wanted mode rides every repeating request (kept across sessions; no flash, none).
        control.flashMode = deviceSession.cameraContext() && deviceSession.cameraContext()->hasFlashInfoAvailable &&
                !deviceSession.cameraContext()->flashInfoAvailable ? 0 : flashModeWanted;
        // AF triggers go out once, as a one-shot copy after the repeating
        // request (which keeps the new AF mode / region at IDLE).
        auto metering = meteringRequestLocked();
        const auto trigger = metering.trigger;
        metering.trigger = CameraFocusTrigger::Idle;
        const bool submitted = requests.submit(deviceSession.session(), deviceSession.request(), control, metering);
        if (submitted && trigger != CameraFocusTrigger::Idle) {
            if (requests.captureAfTrigger(deviceSession.session(), deviceSession.request(), control, trigger))
                focusControls.finishTrigger();
            else
                diag(std::string("CAMERA_AF_TRIGGER_FAILED trigger=") +
                     (trigger == CameraFocusTrigger::Start ? "start" : "cancel"));
        }
        return submitted;
    }

    // No new session came with the change between photo and video: send what was held back.
    void releaseCadenceHoldLocked(std::unique_lock<std::mutex>& lock) {
        if (cadenceHoldUntilMs == 0) return;
        cadenceHoldUntilMs = 0;
        const char* const prefix = std::exchange(cadenceRestart, nullptr);
        if (!prefix || !active || starting) {
            submitRepeatingLocked();
            return;
        }
        diag(std::string(prefix) + " on=" + (cadencePolicy.videoMode() && cadencePolicy.videoFps() == 60 ? "1" : "0"));
        active = false;
        if (!retireSessionLocked(lock, kStopRetireTimeout, prefix)) forceRetireSessionLocked(lock, prefix);
        teardownCameraResourcesLocked(lock);
        active = true;
        startLocked(lock);
    }

    // Back to the normal viewfinder request after full-size stills.
    void restoreViewfinderLocked() {
        if (!fullSizeDecisionRepeating) return;
        fullSizeDecisionRepeating = false;
        diag(std::string("CAMERA_FULL_SIZE_VIEWFINDER_RESTORED sent=") + (submitRepeatingLocked() ? "1" : "0"));
    }

    CameraMeteringRequest meteringRequestLocked() const {
        const auto* geometry = deviceSession.cameraContext() ? &deviceSession.cameraContext()->geometry : nullptr;
        auto request = focusControls.request(spotMetering.region(control, geometry));
        // Expose for faces (Camera2 AE): with no spot of its own, AE meters the AF face (the whole face, not the eye).
        if (!request.aeRegion && geometry && faceOptions().exposure.load(std::memory_order_relaxed) &&
            control.exposureMode == ExposureControlMode::Auto && !control.rawrAeActive && !control.tapAfActive &&
            control.capabilities.maxAeRegions > 0) {
            const auto face = std::find_if(control.faceDetections.begin(), control.faceDetections.end(),
                                           [](const auto& f) { return f.afTarget; });
            const auto chosen = face != control.faceDetections.end() ? face : control.faceDetections.begin();
            if (chosen != control.faceDetections.end()) request.aeRegion = faceFocusRegion(*geometry, *chosen);
        }
        return request;
    }

    void rollbackCameraStartLocked(std::unique_lock<std::mutex>& lock, const std::string& reason) {
        active = false;
        starting = false;
        if (deviceSession.hasSession()) {
            if (!retireSessionLocked(lock, kStopRetireTimeout, "CAMERA_START_FAILURE"))
                forceRetireSessionLocked(lock, "CAMERA_START_FAILURE");
        } else
            deviceSession.rollbackUnacceptedContext();
        teardownCameraResourcesLocked(lock);
        diag("CAMERA_NDK_START_ROLLBACK reason=" + reason);
    }

    void startLocked(std::unique_lock<std::mutex>& lock) {
        if (!active || deviceSession.hasDevice() || starting || shutDown) return;
        fullSizeSequence.reset();
        fullSizeMoreExposures = false;
        fullSizeLastExposureTimestamp = 0;
        fullSizeDecisionRepeating = false;
        if (preferredCameraId.empty() && !routeForLens(profile, lensId) && !profile.lenses.empty()) {
            if (!lensId.empty())
                diag("CAMERA_LENS_FALLBACK from=" + lensId + " to=" + profile.lenses.front().lensId +
                     " reason=lens_not_in_profile");
            lensId = profile.lenses.front().lensId;
        }
        const auto requested = selectedRouteLocked();
        if (!requested) {
            diag("CAMERA_NDK_SELECTION_REJECT lensId=" + lensId + " profile=" + profile.id +
                 " reason=lens_not_in_profile");
            active = false;
            return;
        }
        requests.retire();
        results.reset();
        sensitivityStartup.reset();
        rawrAePending.store(0, std::memory_order_relaxed);
        rawrAeHoldUntilMs = 0;
        rawrAeTakeover = !std::exchange(startCovered, false);
        cadenceHoldUntilMs = 0;
        cadenceRestart = nullptr;
        cameraAeRunning.store(false, std::memory_order_relaxed);
        focusControls.reset(control);
        starting = true;
        LensRoute requestedRoute = *requested;
        if (const auto outcome = applyCameraApiOverride(requestedRoute, systemProperty("debug.rawr.camera_api"));
            !outcome.empty())
            diag("CAMERA_API_OVERRIDE lens=" + requestedRoute.lensId + " " + outcome);
        const std::optional<LensRoute> selected =
            deviceSession.select(requestedRoute, [this](const std::string& line) { diag(line); });
        if (!selected) {
            active = false;
            starting = false;
            return;
        }
        const LensRoute& route = *selected;
        const double previousApertureF = sessionApertureF;
        const std::optional<LensRoute> previousRoute = std::exchange(sessionRoute, route);
        sessionApertureF = requestApertureOf(route);
        if (sessionApertureF <= 0.0)
            if (const auto& ctx = deviceSession.cameraContext(); ctx && !ctx->availableApertures.empty())
                sessionApertureF = *std::min_element(ctx->availableApertures.begin(), ctx->availableApertures.end());
        // Session recreation (notably sensor-mode key changes) must not erase the user's
        // semantic exposure intent. Preserve request-side controls only when
        // reopening the same physical camera; a lens/camera change gets a fresh
        // control state because its legal ranges and capabilities may differ.
        const CameraControlState previousControl = control;
        const bool sameCameraRestart =
            !previousControl.capabilities.cameraId.empty() &&
            (previousControl.capabilities.cameraId == route.cameraId || shotHandover().carrying());
        control = deviceSession.initialControls(route);
        // Vendor full-size modes: the HAL's S/I priority AE crashes the camera
        // provider once it raises gain (vivo X300 Ultra 50 MP); only rawr AE
        // may own S/I there.
        const CameraWorkarounds workarounds = effectiveWorkarounds(route);
        halShutterPriority = control.capabilities.shutterPrioritySupported && !workarounds.appPriorityAe;
        halIsoPriority = control.capabilities.isoPrioritySupported && !workarounds.appPriorityAe;
        applyAePriorityPreferenceLocked();
        publishProfileLocked();
        control.focusRequestId = previousControl.focusRequestId;
        control.whiteBalanceRequestId = previousControl.whiteBalanceRequestId;

        if (sameCameraRestart) {
            const auto mode = previousControl.exposureMode;
            const bool modeSupported =
                mode == ExposureControlMode::Auto ||
                (mode == ExposureControlMode::Manual && control.capabilities.manualExposureSupported) ||
                (mode == ExposureControlMode::ShutterPriority && control.capabilities.shutterPrioritySupported) ||
                (mode == ExposureControlMode::IsoPriority && control.capabilities.isoPrioritySupported);
            control.exposureMode = modeSupported ? mode : ExposureControlMode::Auto;
            control.requestedExposureTimeNs =
                std::clamp(previousControl.requestedExposureTimeNs, control.capabilities.exposureTimeMinNs,
                           control.capabilities.exposureTimeMaxNs);
            control.requestedSensitivity =
                std::clamp(previousControl.requestedSensitivity, control.capabilities.sensitivityMin,
                           control.capabilities.sensitivityMax);
            // An ISO past the sensor's stays past the new camera's too (within its extended range). Dec 24: also an
            // ISO the new range no longer holds (DCG ends at 800: M at 3200 turning DCG on keeps 3200, as 800 + gain).
            const int32_t previousWanted = previousControl.requestedExtendedSensitivity > 0
                                               ? previousControl.requestedExtendedSensitivity
                                               : previousControl.requestedSensitivity;
            control.requestedExtendedSensitivity =
                previousWanted > control.capabilities.sensitivityMax
                    ? std::min(previousWanted, extendedSensitivityMaxLocked())
                    : 0;
            control.requestedEvSteps = std::clamp(previousControl.requestedEvSteps, control.capabilities.evMinSteps,
                                                  control.capabilities.evMaxSteps);
            // Preserve white-balance intent across same-camera restarts (e.g.
            // sensor-mode key changes). A lens/camera change gets fresh WB state because
            // the newly read capabilities/seed may differ.
            const auto wbMode = previousControl.whiteBalanceMode;
            const bool wbSupported =
                wbMode == WhiteBalanceControlMode::Auto ||
                (wbMode == WhiteBalanceControlMode::ManualTempTint && control.capabilities.manualGainsSupported) ||
                std::find(control.capabilities.supportedAwbModes.begin(), control.capabilities.supportedAwbModes.end(),
                          static_cast<uint8_t>(wbMode)) != control.capabilities.supportedAwbModes.end();
            control.whiteBalanceMode = wbSupported ? wbMode : WhiteBalanceControlMode::Auto;
            control.requestedWhiteBalanceTemperatureK =
                std::clamp(previousControl.requestedWhiteBalanceTemperatureK, 2000, 10000);
            control.requestedWhiteBalanceTint = std::clamp(previousControl.requestedWhiteBalanceTint, -50, 50);
            // Same-sensor restart keeps the manual entry baseline so an
            // in-progress manual session doesn't snap to absolute gains.
            // A new camera gets fresh state from readInitial (above).
            control.manualWhiteBalanceEntryGains = previousControl.manualWhiteBalanceEntryGains;
            control.hasManualWhiteBalanceEntryGains = previousControl.hasManualWhiteBalanceEntryGains;
            control.manualWhiteBalanceEntryTempK = previousControl.manualWhiteBalanceEntryTempK;
            control.manualWhiteBalanceEntryTint = previousControl.manualWhiteBalanceEntryTint;
            // The colour transform manual gains are sent with is learnt only from auto frames, so a restart in
            // manual never learns it again: without it every request fell back to auto white balance while the
            // UI still showed the manual value (1x after a 50 MP shot, Nov 27).
            control.manualWhiteBalanceTransformSeed = previousControl.manualWhiteBalanceTransformSeed;
            control.hasManualWhiteBalanceTransformSeed = previousControl.hasManualWhiteBalanceTransformSeed;
            control.focusMode = previousControl.focusMode;
            control.requestedManualFocusNormalized = previousControl.requestedManualFocusNormalized;
            // Dec 19 (user): the AF-L distance went with the old session, so after a trip to Settings AF-L was a
            // plain AUTO lock the driver refocused (sharpness test on a tripod: the shots before Settings were
            // focused farther than the ones after). The held distance is the user's choice: keep it, as
            // invalidateFocusKeepingAfLock does for a failed still.
            // Dec 29: on camera 0. The other cameras focus again at the lock's point (relockLocked).
            const auto lockedAt = previousControl.afLockHoldDiopters;
            relockSinceMs = 0;
            relockPending = control.focusMode == FocusControlMode::LockedAuto && !lockedAt;
            if (control.focusMode == FocusControlMode::LockedAuto && lockedAt && std::isfinite(*lockedAt) &&
                control.capabilities.manualFocusSupported && control.capabilities.focusDistanceReadoutTrustworthy) {
                control.afLockHoldDiopters = lockedAt;
                control.afState = ACAMERA_CONTROL_AF_STATE_FOCUSED_LOCKED;
                diag("CAMERA_CONTROL_REQUEST afLockHold diopters=" + std::to_string(*control.afLockHoldDiopters) +
                     " restored=1");
            }
            diag("CAMERA_CONTROL_INTENT_RESTORED cameraId=" + route.cameraId +
                 " exposureMode=" + std::to_string(static_cast<int>(control.exposureMode)) +
                 " shutterNs=" + std::to_string(control.requestedExposureTimeNs) +
                 " sensitivity=" + std::to_string(control.requestedSensitivity) +
                 " extended=" + std::to_string(control.requestedExtendedSensitivity) +
                 " wbMode=" + std::to_string(static_cast<int>(control.whiteBalanceMode)));
        }
        // X14U (Dec 23, user: "a brief exposure flash when changing lenses"): a new lens started on the camera's own AE
        // until rawr AE's first pair (3.2x after the 1x at night: 70 ms where rawr AE then chose 30 ms, +1.2 EV for
        // ~0.6 s). Rawr AE's last pair now carries over, scaled by the f-numbers and its digital gain: ISO first,
        // the shutter never longer than before (so the lens's slowest-shutter choice holds), the camera's limits.
        rawrAeSeeded = false;
        // Same camera too (user: "at camera start" — a restart of the same lens began 40 ms where rawr AE ran 30 ms).
        // Dec 27 (user: a flash choosing Video, and maybe on returning to the app): every start where the last exposure
        // still fits, in A, S and I; 0.5x <-> 1x are one camera here and were left out. DCG on / off, 50 MP, the first
        // start and coming back to the app start on the camera's own AE, which meters the light there is.
        const bool seedRoute = previousRoute && canCarryExposure(*previousRoute, route) && lastRawrAeMs > 0 &&
                               monotonicMs() - lastRawrAeMs <= kCarryExposureMs;
        if (seedRoute && systemProperty("debug.rawr.ae_seed") != "0" &&
            lastRawrAeExposureNs > 0 && lastRawrAeSensitivity > 0 && rawrAeConfig.enabled &&
            control.exposureMode != ExposureControlMode::Manual && control.capabilities.manualExposureSupported &&
            control.capabilities.sensitivityMax > 0 && previousApertureF > 0.0 && sessionApertureF > 0.0 &&
            previousControl.flashMode != 1 && previousControl.flashMode != 2) {
            const double gainEv = std::clamp<double>(rawrAeDigitalGainEv.load(std::memory_order_relaxed), 0.0, 4.0);
            const double ratio = (sessionApertureF / previousApertureF) * (sessionApertureF / previousApertureF);
            const auto [shutter, iso] = seedRawrAe({lastRawrAeExposureNs, lastRawrAeSensitivity}, ratio, gainEv,
                                                   rawrAeSeedLimitsLocked());
            const double wantedLog = std::log2(double(lastRawrAeExposureNs) * lastRawrAeSensitivity * ratio);
            const double pairLog = std::log2(double(shutter) * iso);
            control.rawrAeActive = true;
            control.rawrAeExposureTimeNs = shutter;
            control.rawrAeSensitivity = iso;
            rawrAeSeeded = true;
            // Shown as bright as before, also what the new pair can't hold (ISO at its end, a frame's time).
            rawrAeSeedShownLog = wantedLog + double(rawrAeShownEv.load(std::memory_order_relaxed));
            {
                std::lock_guard<std::mutex> published(rawrAeContextMutex);
                rawrAePublished.seedGeneration = deviceSession.generation();
                rawrAePublished.seedShownLog = rawrAeSeedShownLog;
            }
            diag("CAMERA_RAWR_AE_SEED lensId=" + route.lensId + " f=" + std::to_string(previousApertureF) + "->" +
                 std::to_string(sessionApertureF) + " gainEv=" + std::to_string(gainEv) + " iso=" +
                 std::to_string(lastRawrAeSensitivity) + "->" + std::to_string(iso) + " shutterNs=" +
                 std::to_string(lastRawrAeExposureNs) + "->" + std::to_string(shutter) + " shownEv=" +
                 std::to_string(rawrAeSeedShownLog - pairLog));
            // From here on the last pair is this lens's: a start that has to be repeated carries it over again.
            lastRawrAeExposureNs = shutter;
            lastRawrAeSensitivity = iso;
            rawrAeDigitalGainEv.store(float(std::max(0.0, wantedLog + gainEv - pairLog)), std::memory_order_relaxed);
            rawrAeShownEv.store(float(rawrAeSeedShownLog - pairLog), std::memory_order_relaxed);
        }
        control.oisEnabled = oisEnabledPreference;
        control.faceDetectionEnabled = faceDetectionPreference;
        control.requestedAntibandingMode = antibandingPreference;
        control.autoMinFps = std::clamp(autoMinFpsPreference, 5, 30);
        // X14U (Dec 27): known before the session is made. It came with the first tick: the frame rate changed from
        // 14..30 to 30..30 a moment into every video session, and the camera service rebuilt it (0.2 s without frames).
        control.videoCadence = cadencePolicy.videoMode();
        control.videoPreviewFps = cadencePolicy.videoFps();
        control.idleAtRecordingFps = previousControl.idleAtRecordingFps;
        const auto fixedFpsSupported = [&] {
            return std::any_of(control.capabilities.aeTargetFpsRanges.begin(),
                               control.capabilities.aeTargetFpsRanges.end(), [&](const auto& range) {
                                   return range[0] == recordingFpsPreference && range[1] == recordingFpsPreference;
                               }) ||
                   (recordingFpsPreference == 60 && control.capabilities.sixtyFpsCapable());  // X14U
        };
        control.recordingFps = recordingFpsPreference > 0 && fixedFpsSupported() ? recordingFpsPreference : 0;
        cadencePolicy.setRecordingFps(control.recordingFps);
        if (!sameCameraRestart) cadencePolicy.clearShutterAngle();
        applyHeldShutterLocked();
        // Vendor full-size modes (vivo X300 Ultra 50 MP) crash the camera
        // provider on an AF region change (its focus search, in dim scenes) and
        // on a request without a target fps range (AE off). Continuous AF
        // without regions and manual focus stay.
        // Device safety survives imported/user-edited lens profiles.
        control.capabilities.tapAfHoldsUntilNextTap = workarounds.holdTapFocus;
        control.capabilities.keepTemplateRegions = workarounds.keepTemplateRegions;
        control.capabilities.faceAfSteering = !control.capabilities.tapAfHoldsUntilNextTap;
        static const bool x14u = [] {
            char device[PROP_VALUE_MAX] = {};
            __system_property_get("ro.product.device", device);
            return std::string(device) == "aurora";
        }();
        farCheckInfinity = farFocusInfinity(x14u, route.cameraId, route.physicalCameraId);
        control.capabilities.dngOnly =
            route.photoStream && uint64_t(route.photoStream->width) * route.photoStream->height > kDngOnlyPixels;
        control.capabilities.frameRate = route.frameRate;
        control.capabilities.minimalRequestDefaults = route.requestDefaults == RequestDefaults::Minimal;
        if (workarounds.noTapFocus) {
            control.capabilities.tapAfSupported = false;
            control.capabilities.maxAfRegions = 0;
        }
        if (workarounds.alwaysSendFrameRate) control.capabilities.targetFpsRangeRequired = true;
        // The white-balance readout and Manual WB translate the camera's white through the same calibration the
        // render uses (placeholder repair, borrowed sibling colour, selected lens profile), so the temperature shown
        // describes the picture.
        control.capabilities.wbDisplayCalibration = deviceSession.cameraContext()->color;
        diag(describeCameraControlCapabilities(control));

        diag(metadata::describe(*deviceSession.cameraContext()));
        // Verified models stream RAW alone. Elsewhere a small YUV stream rides
        // along: some HALs (MediaTek) accept a RAW-only session but never
        // deliver a RAW buffer. Vendor full-size modes (unlisted streams) are
        // always RAW-only: the HAL can't scale an 8160-wide readout down to the
        // companion size and fails every request (X300 Ultra CN, Android 17).
        // `debug.rawr.companion_stream 0|1` overrides.
        const std::string companionOverride = systemProperty("debug.rawr.companion_stream");
        const std::string companionRouteKey = route.cameraId + '/' + route.physicalCameraId;
        // Capture-stream routes default to a YUV output: vivo seamless stills
        // require it. Other recipes can explicitly opt out.
        // The companion the unverified-device rule adds may be dropped by the
        // start ladder; a forced one (override, capture-stream route) may not.
        const bool companionByRule = !route.disableCompanion && companionOverride != "0" &&
                                     !builtInMatch.verified && !workarounds.noAutoCompanion;
        const bool ladderEligible = CameraStartLadder::eligible(companionByRule, route.photoStream.has_value(),
                                                                route.companionSize.has_value(), companionOverride == "1");
        const std::string ladderKey = route.lensId + '|' + describeRoute(route);
        const int64_t viewfinderExposureNs =
            control.exposureMode == ExposureControlMode::Auto ? 0 : control.requestedExposureTimeNs;
        if (effectiveCameraApi(route) == CameraApi::Java && !javaCameraBackendInstalled()) {
            // Operating mode and stream use case exist only on the Java API. Fail visibly; running the lens without
            // them would give a different mode with no explanation.
            diag("CAMERA_API lens=" + route.lensId + " cameraApi=java available=0 reason=not_installed");
            control.capabilities.lensUnavailable = true;
            rollbackCameraStartLocked(lock, "backend_unavailable");
            return;
        }
        const auto ladderPlan =
            startLadder.begin(ladderKey, deviceSession.generation(), monotonicMs(), viewfinderExposureNs, ladderEligible);
        ladderGeneration.store(startLadder.watching(deviceSession.generation()) ? deviceSession.generation() : 0,
                               std::memory_order_release);
        if (ladderPlan == CameraStartLadder::Plan::GaveUp) {
            diag("CAMERA_START_LADDER lens=" + route.lensId + " step=gave_up action=not_started");
            control.capabilities.lensUnavailable = true;
            rollbackCameraStartLocked(lock, "start_ladder_gave_up");
            return;
        }
        const SessionRecipe recipe = resolveSessionRecipe(
            route, RecipeInputs{companionOverride == "1",
                                companionByRule && ladderPlan != CameraStartLadder::Plan::RawOnly &&
                                    !rawOnlyRoutes.count(companionRouteKey)});
        const bool companionStream = recipe.companion.has_value();
        if (route.disableCompanion)
            diag("CAMERA_COMPANION_DISABLED lens=" + route.lensId + " source=profile");
        if (ladderPlan == CameraStartLadder::Plan::RawOnly)
            diag("CAMERA_START_LADDER lens=" + route.lensId + " step=raw_only companion=0");
        std::ostringstream selection;
        selection << "CAMERA_NDK_SELECTION profile=" << profile.id << " model=" << deviceModel
                  << " lensId=" << route.lensId << " cameraId=" << route.cameraId
                  << " physicalCameraId=" << (route.physicalCameraId.empty() ? "none" : route.physicalCameraId)
                  << " generation=" << deviceSession.generation() << " raw=" << route.stream.width << 'x'
                  << route.stream.height << " rawFormat=" << geometry::rawPixelFormatName(route.stream.format)
                  << " ingress=" << (experimentalZeroCopyEnabled ? "imported_AHB_STORAGE_direct" : "vkCmdCopyImage")
                  << " zeroCopy=" << (experimentalZeroCopyEnabled ? "true" : "false") << " accessRoute=" << accessRoute
                  << " companion=" << (companionStream ? 1 : 0);
        diag(selection.str());
        const auto setupGeneration = deviceSession.generation();
        const auto setupContext = deviceSession.cameraContext();
        const auto setupCapabilities = control.capabilities;
        diag("CAMERA_START_CONFIGURE_BEGIN generation=" + std::to_string(setupGeneration));
        // Session-facing operations must never run under the camera mutex.
        lock.unlock();
        bool configured = false;
        ANativeWindow* window = nullptr;
        ANativeWindow* captureWindow = nullptr;
        try {
            configured = callbacks.configurePreview &&
                         callbacks.configurePreview(setupGeneration, *setupContext, setupCapabilities);
            if (configured && callbacks.createRawWindow)
                window = callbacks.createRawWindow(setupGeneration, route.stream.width, route.stream.height,
                                                   route.stream.format);
            if (configured && window && route.photoStream && callbacks.createCaptureWindow)
                captureWindow = callbacks.createCaptureWindow(setupGeneration, route.photoStream->width,
                                                              route.photoStream->height,
                                                              route.photoStream->format);
        } catch (...) {
            configured = false;
        }
        lock.lock();
        if (!active || shutDown || setupGeneration != deviceSession.generation()) {
            lock.unlock();
            if (window && callbacks.destroyRawWindow) callbacks.destroyRawWindow(setupGeneration);
            if (captureWindow && callbacks.destroyCaptureWindow) callbacks.destroyCaptureWindow(setupGeneration);
            lock.lock();
            return;
        }
        if (!configured || !window || (route.photoStream && !captureWindow)) {
            // Not handed to the device session yet: nothing else owns them.
            lock.unlock();
            if (configured && window && callbacks.destroyRawWindow) callbacks.destroyRawWindow(setupGeneration);
            if (captureWindow && callbacks.destroyCaptureWindow) callbacks.destroyCaptureWindow(setupGeneration);
            lock.lock();
            rollbackCameraStartLocked(lock, !configured ? "configure_preview"
                                            : !window   ? "create_raw_window"
                                                        : "create_capture_window");
            return;
        }
        deviceSession.setRawWindow(window);
        deviceSession.setCaptureWindow(captureWindow);
        fullSizeBurstLimit = route.mergeFrameLimit;
        fullSizeBurstSequential = route.mergeFramesOneByOne;
        const auto stillCurrent = [&] {
            return active && !shutDown && setupGeneration == deviceSession.generation();
        };
        const bool opened = deviceSession.open(route, ndkCallbacks,
            [this](const std::string& line) { diag(line); }, lock, stillCurrent);
        // A stop or lens switch may have retired this start while open waited.
        // Its teardown owns the old window; do not roll back a newer generation.
        if (!stillCurrent()) return;
        const bool sessionCreated = opened && deviceSession.createSession(window, selected, recipe, control, meteringRequestLocked(),
                                         ndkCallbacks, requests, [this](const std::string& line) { diag(line); },
                                         [&](int32_t delayMs) {
                                             captureChanged.wait_for(lock, std::chrono::milliseconds(delayMs),
                                                                     [&] { return !stillCurrent(); });
                                             return stillCurrent();
                                         });
        if (!stillCurrent()) return;
        if (!sessionCreated) {
            // Some HALs reject RAW + YUV at configure time (observed: physical
            // RAW16 + YUV on a Xiaomi logical camera). Retry this route once
            // RAW-only through a full reopen: the failed configure can take
            // the device down with it.
            const bool retryRawOnly =
                opened && companionStream && companionOverride != "1" && !route.companionSize &&
                (ladderEligible ? !startLadder.rawOnly(ladderKey) : rawOnlyRoutes.insert(companionRouteKey).second);
            if (retryRawOnly) {
                if (ladderEligible) startLadder.configureRejected(ladderKey);
                rollbackCameraStartLocked(lock, "companion_session_rejected");
                if (shutDown) return;
                diag("CAMERA_COMPANION_FALLBACK route=" + companionRouteKey + " retry=raw_only");
                active = true;
                startLocked(lock);
                return;
            }
            rollbackCameraStartLocked(lock, "device_or_session");
            return;
        }
        starting = false;
        // The companion only has to start the pipeline. Producing it on every
        // frame holds each capture result back about a frame behind its RAW
        // image, which starves the preview pairer.
        // A profile companion stays targeted: the mode needs it on every frame.
        companionDetachGeneration.store(companionStream && recipe.companion->detach ? deviceSession.generation() : 0,
                                        std::memory_order_release);
        diag("CAMERA_START_DONE generation=" + std::to_string(deviceSession.generation()));
    }

    bool retireSessionLocked(std::unique_lock<std::mutex>& lock, std::optional<std::chrono::milliseconds> timeout,
                             const char* prefix) {
        return deviceSession.retire(lock, timeout, prefix, [this](const std::string& line) { diag(line); });
    }

    // Last-resort recovery when onClosed never arrives (observed after
    // ACAMERA_ERROR_CAMERA_DEVICE from a stop racing a start). Orphans the
    // closing session: onSessionClosed only clears matching pointers and
    // deletes its own context, so a late arrival stays harmless, while the
    // leaked context is bounded to one small struct per wedge. Must be
    // followed by teardownCameraResourcesLocked() so the next start reopens
    // the device instead of no-op'ing on the leaked handle.
    // Logs a start-ladder step. Returns true when the start failed and the
    // caller must request a restart (a device error restarts on its own).
    bool noteLadderOutcomeLocked(CameraStartLadder::Outcome outcome, const char* reason) {
        using Outcome = CameraStartLadder::Outcome;
        if (outcome == Outcome::None) return false;
        ladderGeneration.store(0, std::memory_order_release);
        const char* step = outcome == Outcome::Retry          ? "retry"
                           : outcome == Outcome::RetryRawOnly ? "raw_only"
                                                              : "gave_up";
        diag("CAMERA_START_LADDER lens=" + lensId + " step=" + step + " reason=" + reason +
             " generation=" + std::to_string(deviceSession.generation()));
        return true;
    }

    void forceRetireSessionLocked(std::unique_lock<std::mutex>&, const char* prefix) {
        deviceSession.forceRetire(prefix, [this](const std::string& line) { diag(line); });
    }

    void teardownCameraResourcesLocked(std::unique_lock<std::mutex>& lock) {
        if (deviceSession.hasSession()) {
            diag("CAMERA_NDK_TEARDOWN_DEFERRED reason=session_not_retired");
            return;
        }
        fullSizeSequence.reset();
        fullSizeMoreExposures = false;
        fullSizeLastExposureTimestamp = 0;
        fullSizeDecisionRepeating = false;
        preparingFocus = false;
        retainFullSizeFocus = false;
        pendingFocus = {};
        pendingFocusMode = {};
        fullSizeFocusDistance.reset();
        control.viewfinderFocusHold.reset();
        focusHoldFramesLeft = 0;
        prelockActive = false;
        // Dec 19: keep an AF-L distance through the teardown so a same-camera restart (back from Settings) can
        // restore it; dropping it here left AF-L a plain AUTO lock that opened at infinity.
        invalidateFocusKeepingAfLock(control);
        captureChanged.notify_all();
        focusControls.reset(control);
        const auto retired = deviceSession.release([this](const std::string& line) { diag(line); });
        requests.retire();
        starting = false;
        // Session cleanup takes its mutex. Generation scopes cleanup to its reader.
        lock.unlock();
        if (retired.destroy && callbacks.destroyRawWindow) callbacks.destroyRawWindow(retired.generation);
        if (retired.destroy && callbacks.destroyCaptureWindow) callbacks.destroyCaptureWindow(retired.generation);
        lock.lock();
    }

    void shutdown() {
        std::unique_lock<std::mutex> lock(mutex);
        if (shutDown) return;
        shutDown = true;
        active = false;

        // Callback contexts retain CallbackLifetime, whose owner is revoked in
        // ~Impl. A broken HAL must not block app shutdown indefinitely.
        if (!retireSessionLocked(lock, kStopRetireTimeout, "CAMERA_SHUTDOWN")) {
            forceRetireSessionLocked(lock, "CAMERA_SHUTDOWN");
        }
        teardownCameraResourcesLocked(lock);
    }

    void steerAfToFacesLocked() {
        if (fullSizeSequence.busy() || retainFullSizeFocus) return;
        const auto change = focusControls.steerFaces(
            control, deviceSession.cameraContext() ? &deviceSession.cameraContext()->geometry : nullptr,
            deviceSession.request() && deviceSession.session());
        if (change == FaceFocusChange::None) return;
        submitRepeatingLocked();
        if (change == FaceFocusChange::Cleared) {
            diag("CAMERA_FACE_AF_REGION cleared reason=no_faces");
            return;
        }
        const auto selected = std::find_if(control.faceDetections.begin(), control.faceDetections.end(),
                                           [](const auto& f) { return f.afTarget; });
        if (selected == control.faceDetections.end()) return;
        const auto& face = *selected;
        const auto region = focusControls.request(std::nullopt).afRegion;
        std::ostringstream d;
        d << "CAMERA_FACE_AF_REGION face=" << face.x << ',' << face.y << ',' << face.w << ',' << face.h
          << " score=" << static_cast<int>(face.score) << " eye=" << face.afEye.has_value() << " region=" << (*region)[0] << ',' << (*region)[1] << ','
          << (*region)[2] << ',' << (*region)[3];
        diag(d.str());
    }

    void cameraDeviceEvent(uint64_t callbackGeneration, const std::string& message) override {
        // Diagnostic publication does not enter the session mutex.
        std::lock_guard<std::mutex> lock(mutex);
        if (callbackGeneration == deviceSession.generation()) diag(message);
    }
    void cameraCaptureStarted(uint64_t callbackGeneration, const CameraRequest* requestCopy, int64_t sensorTimestamp) override {
        // Validate before reading borrowed provenance, including late callbacks
        // from a forcibly retired session whose request storage is gone.
        std::lock_guard<std::mutex> lock(mutex);
        if (callbackGeneration != deviceSession.generation() || !active) return;
        const uint64_t tag = longExposureTag.load(std::memory_order_relaxed);
        if (tag == 0) return;
        void* userContext = nullptr;
        if (!requestCopy || requestCopy->userContext(&userContext) != ACAMERA_OK || !userContext) return;
        if (static_cast<const CameraRequestProvenance*>(userContext)->optimizedStillRequestId != tag) return;
        if (deviceSession.hasCaptureStream())
            fullSizeLastExposureTimestamp = sensorTimestamp + longExposureNs.load(std::memory_order_relaxed);
        const int64_t now = monotonicMs();
        // The started callback can arrive after the sensor already exposed:
        // this HAL reports a long/full-size start at readout, ~one exposure
        // late. The timestamp param is the exposure start (BOOTTIME, like
        // SENSOR_TIMESTAMP): convert it to the MONOTONIC domain, correct the
        // predicted total to the true hold, and feed the queue estimate. Only
        // the total changes, so the ring never jumps backwards.
        int64_t frameStartMs = now;
        if (sensorTimestamp > 0) {
            const int64_t sensorBootMs = sensorTimestamp / 1000000;
            const int64_t suspendSkewMs = bootMs() - now;
            const int64_t candidate = sensorBootMs - suspendSkewMs;
            if (candidate > 0 && candidate <= now) frameStartMs = candidate;
        }
        // Rawr 17U fork: the 17U calls back at the end of a 30 s frame with a timestamp ~4 s before the callback (not
        // the exposure start): the ring then added another exposure and counted ~25 s past the photo. A callback a
        // whole exposure (or more) after the submit means the frame is over: it cannot have started later than
        // one exposure before now. The burst's first frame only (later ones start an exposure or more after it).
        if (const int64_t submitAtMs = longExposureSubmitMs.load(std::memory_order_relaxed);
            submitAtMs > 0 && now - submitAtMs >= longExposureNs.load(std::memory_order_relaxed) / 1000000 &&
            longExposureStartsLeft.load(std::memory_order_relaxed) >= longExposureCount.load(std::memory_order_relaxed))
            frameStartMs = std::max(submitAtMs,
                                    std::min(frameStartMs, now - longExposureNs.load(std::memory_order_relaxed) / 1000000));
        // Ring start stays at the press (first submit wins); only correct the
        // total to submit-to-true-end. The end is set on the last start of a
        // burst (see StartsLeft below).
        // Frames of the burst still to expose, this one included.
        const int32_t framesLeft = std::max(1, longExposureStartsLeft.fetch_sub(1, std::memory_order_relaxed));
        const int64_t frameMs = longExposureNs.load(std::memory_order_relaxed) / 1000000;
        // Measure the burst's gap between frames (start to start, minus the
        // exposure) for the frames still to come and the next capture.
        auto& gapEst = longExposureGapEstMs[longExposureGapSlot.load(std::memory_order_relaxed) ? 1 : 0];
        const int64_t lastStartMs = longExposureLastStartMs.exchange(frameStartMs, std::memory_order_relaxed);
        if (lastStartMs > 0 && frameStartMs > lastStartMs) {
            const int64_t gapMs = frameStartMs - lastStartMs - frameMs;
            if (gapMs >= 0 && gapMs <= 10000) {
                const int64_t prev = gapEst.load(std::memory_order_relaxed);
                gapEst.store((prev + gapMs * 3) / 4, std::memory_order_relaxed);
            }
        }
        const int64_t gapMs = gapEst.load(std::memory_order_relaxed);
        const int64_t submitMs = longExposureSubmitMs.load(std::memory_order_relaxed);
        if (submitMs > 0 && frameStartMs >= submitMs) {
            const int64_t queueSampleMs = frameStartMs - submitMs;
            if (queueSampleMs <= 10000 && framesLeft >= longExposureCount.load(std::memory_order_relaxed)) {
                const int64_t prev = longExposureQueueEstMs.load(std::memory_order_relaxed);
                longExposureQueueEstMs.store((prev * 7 + queueSampleMs) / 8, std::memory_order_relaxed);
            }
            longExposureTotalMs.store(frameStartMs - submitMs + framesLeft * frameMs + (framesLeft - 1) * gapMs +
                                          kReadoutMarginMs,
                                      std::memory_order_relaxed);
        }
        if (framesLeft <= 1)
            longExposureEndMs.store(frameStartMs + frameMs + kReadoutMarginMs, std::memory_order_relaxed);
        // Rawr 17U fork: the ring's timing per long frame (the 17U's 30 s shot finished while the ring still counted).
        diag("CAMERA_LONG_EXPOSURE_STARTED tag=" + std::to_string(tag) + " callbackAfterSubmitMs=" +
             std::to_string(submitMs > 0 ? now - submitMs : -1) + " startAfterSubmitMs=" +
             std::to_string(submitMs > 0 ? frameStartMs - submitMs : -1) + " fromSensor=" +
             std::string(frameStartMs != now ? "1" : "0") + " ringTotalMs=" +
             std::to_string(longExposureTotalMs.load(std::memory_order_relaxed)) + " framesLeft=" +
             std::to_string(framesLeft));
    }
    void cameraCaptureFailed(uint64_t callbackGeneration) override {
        // Set once at construction; the receiver checks the generation.
        if (callbacks.captureFailed) callbacks.captureFailed(callbackGeneration);
        if (ladderGeneration.load(std::memory_order_acquire) != callbackGeneration) return;
        bool restart = false;
        {
            std::lock_guard<std::mutex> lock(mutex);
            if (callbackGeneration != deviceSession.generation()) return;
            restart = noteLadderOutcomeLocked(startLadder.captureFailed(callbackGeneration), "capture_failed");
        }
        if (restart && callbacks.acquisitionFailed) callbacks.acquisitionFailed(callbackGeneration, 0);
    }
    void cameraStillFailed(uint64_t generation, const CameraRequest* request, const char* kind, int64_t frameNumber,
                           int reason) override {
        uint64_t tag = 0;
        {
            std::lock_guard<std::mutex> lock(mutex);
            if (generation != deviceSession.generation()) return;
            void* provenance = nullptr;
            if (!request || request->userContext(&provenance) != ACAMERA_OK || !provenance) return;
            tag = static_cast<const CameraRequestProvenance*>(provenance)->optimizedStillRequestId;
            if (!tag) return;
            // Every failed still is logged, past the per-session cap on failure lines: it is what the bundle is for.
            diag(std::string("CAMERA_STILL_FAILED tag=") + std::to_string(tag) + " kind=" + kind +
                 " frame=" + std::to_string(frameNumber) + " reason=" + std::to_string(reason) +
                 " lens=" + control.capabilities.lensId);
            if (tag == metadata::kFullSizeDecisionRequestId) {
                // Not a capture: the still that follows is still submitted.
                if (fullSizeDecision == FullSizeDecision::Waiting) fullSizeDecision = FullSizeDecision::Failed;
                captureChanged.notify_all();
                return;
            }
            invalidateFocusKeepingAfLock(control);
            // A failed still must not leave the shutter ring spinning: a
            // pending cue (startMs 0, end -1) would otherwise never expire.
            if (tag == longExposureTag.load(std::memory_order_relaxed)) {
                longExposureTag.store(0, std::memory_order_relaxed);
                longExposureStartMs.store(-1, std::memory_order_relaxed);
            longExposureSubmitMs.store(-1, std::memory_order_relaxed);
            }
            captureChanged.notify_all();
        }
        if (callbacks.acquisitionFailed) callbacks.acquisitionFailed(generation, tag);
    }
    void cameraDeviceFailed(uint64_t generation) override {
        {
            std::lock_guard<std::mutex> lock(mutex);
            if (generation != deviceSession.generation()) return;
            // The restart that follows (acquisitionFailed below) uses the new step.
            (void)noteLadderOutcomeLocked(startLadder.deviceFailed(generation), "device_error");
            fullSizeSequence.fail();
            longExposureTag.store(0, std::memory_order_relaxed);
            longExposureStartMs.store(-1, std::memory_order_relaxed);
            longExposureSubmitMs.store(-1, std::memory_order_relaxed);
            invalidateFocusKeepingAfLock(control);
            captureChanged.notify_all();
        }
        if (callbacks.acquisitionFailed) callbacks.acquisitionFailed(generation, 0);
    }
    void cameraSequenceEnded(uint64_t generation, int sequence, bool aborted) override {
        uint64_t failedTag = 0;
        {
            std::lock_guard<std::mutex> lock(mutex);
            if (generation != deviceSession.generation()) return;
            const auto tag = fullSizeSequence.complete(generation, sequence);
            if (!tag) return;
            if (aborted) {
                failedTag = *tag;
                fullSizeMoreExposures = false;
                fullSizeLastExposureTimestamp = 0;
                if (*tag == longExposureTag.load(std::memory_order_relaxed)) {
                    longExposureTag.store(0, std::memory_order_relaxed);
                    longExposureStartMs.store(-1, std::memory_order_relaxed);
            longExposureSubmitMs.store(-1, std::memory_order_relaxed);
                }
            }
            restoreViewfinderLocked();
            prelockActive = false;
            // A remosaic still (1x 50 MP single frame) switches the sensor mode and the HAL
            // resets the lens when the preview mode comes back; continuous AF then hunted from infinity.
            // Hold the preview at the pre-still distance for a few frames, then hand back to continuous AF.
            if (!aborted && !retainFullSizeFocus && fullSizeFocusDistance && std::isfinite(*fullSizeFocusDistance) &&
                control.focusMode == FocusControlMode::Continuous && !control.tapAfActive &&
                control.capabilities.manualFocusSupported) {
                control.viewfinderFocusHold = *fullSizeFocusDistance;
                focusHoldFramesLeft = kFocusHoldFrames;
                diag("CAMERA_FOCUS_HOLD diopters=" + std::to_string(*fullSizeFocusDistance) +
                     " frames=" + std::to_string(kFocusHoldFrames) +
                     " sent=" + (submitRepeatingLocked() ? "1" : "0"));
            }
            if (!retainFullSizeFocus || aborted) {
                fullSizeFocusDistance.reset();
                retainFullSizeFocus = false;
            }
            captureChanged.notify_all();
        }
        if (failedTag && callbacks.acquisitionFailed) callbacks.acquisitionFailed(generation, failedTag);
    }
    void cameraSessionClosed(uint64_t callbackGeneration, const void* session) override {
        std::lock_guard<std::mutex> lock(mutex);
        diag("CAMERA_NDK_SESSION_CLOSED generation=" + std::to_string(callbackGeneration));
        deviceSession.sessionClosed(callbackGeneration, session);
    }
    void cameraCaptureCompleted(uint64_t callbackGeneration, const CameraRequest* requestCopy,
                                const ACameraMetadata* result) override {
        std::unique_lock<std::mutex> lock(mutex);
        results.auditCallback(callbackGeneration, deviceSession.generation(), active,
                              bool(deviceSession.cameraContext()), result != nullptr);
        // Validate before decoding a request's borrowed provenance pointer.
        if (!active || callbackGeneration != deviceSession.generation() || !deviceSession.cameraContext() || !result)
            return;
        deviceSession.logKeyResultsOnce(result, [this](const std::string& line) { diag(line); });
        if (deviceSession.probe50()) {
            // X14U 50 MP probe: what AF and the lens do on the companion-only preview (every 3rd result) and on the
            // full-size still (every one with a frame duration over 60 ms).
            auto u8 = [&](uint32_t tag) -> int {
                ACameraMetadata_const_entry e{};
                return ACameraMetadata_getConstEntry(result, tag, &e) == ACAMERA_OK && e.count > 0 ? int(e.data.u8[0]) : -1;
            };
            auto f32 = [&](uint32_t tag) -> float {
                ACameraMetadata_const_entry e{};
                return ACameraMetadata_getConstEntry(result, tag, &e) == ACAMERA_OK && e.count > 0 ? e.data.f[0] : -1.0f;
            };
            auto i64 = [&](uint32_t tag) -> long long {
                ACameraMetadata_const_entry e{};
                return ACameraMetadata_getConstEntry(result, tag, &e) == ACAMERA_OK && e.count > 0 ? (long long)e.data.i64[0] : -1LL;
            };
            const long long frameNs = i64(ACAMERA_SENSOR_FRAME_DURATION);
            if (++probe50Results % 3 == 0 || frameNs > 60'000'000LL)
                diag("PROBE50_RESULT n=" + std::to_string(probe50Results) + " afMode=" + std::to_string(u8(ACAMERA_CONTROL_AF_MODE)) +
                     " afState=" + std::to_string(u8(ACAMERA_CONTROL_AF_STATE)) + " lensState=" + std::to_string(u8(ACAMERA_LENS_STATE)) +
                     " focus=" + std::to_string(f32(ACAMERA_LENS_FOCUS_DISTANCE)) + " aeState=" + std::to_string(u8(ACAMERA_CONTROL_AE_STATE)) +
                     " exposureNs=" + std::to_string(i64(ACAMERA_SENSOR_EXPOSURE_TIME)) + " frameNs=" + std::to_string(frameNs));
        }
        auto actions = results.process(requestCopy, result, control, deviceSession.cameraContext(),
                                       deviceSession.staticLevels(), deviceSession.captureStaticLevels(), deviceSession.hasCaptureStream(), deviceSession.sensorModeOverridden(),
                                       requests.latestSubmittedSerial());
        captureChanged.notify_all();
        if (!actions.frame) return;
        // The decision frame only fills the discarded companion: no viewfinder
        // or capture consumer may see its metadata.
        if (actions.frame->optimizedStillRequestId == metadata::kFullSizeDecisionRequestId) {
            diag("CAMERA_FULL_SIZE_DECISION_RESULT iso=" + std::to_string(actions.frame->sensitivity) +
                 " exposureNs=" + std::to_string(actions.frame->exposureTimeNs));
            if (fullSizeDecision == FullSizeDecision::Waiting) fullSizeDecision = FullSizeDecision::Seen;
            captureChanged.notify_all();
            return;
        }
        // The first preview frames after the still still show the HAL's reset lens (one frame on the Xiaomi 17 Ultra):
        // keep them off the viewfinder, as Rexture's frozen preview already does for its burst.
        if (control.viewfinderFocusHold && !actions.optimizedStill &&
            focusHoldFramesLeft > kFocusHoldFrames - kFocusHoldHiddenFrames)
            actions.frame->hidePreview = true;
        if (control.viewfinderFocusHold && !actions.optimizedStill && !(prelockActive && fullSizeSequence.busy()) &&
            --focusHoldFramesLeft <= 0) {
            control.viewfinderFocusHold.reset();
            focusHoldFramesLeft = 0;
            diag(std::string("CAMERA_FOCUS_HOLD_RELEASED sent=") + (submitRepeatingLocked() ? "1" : "0"));
        }
        if (actions.optimizedStill && deviceSession.hasCaptureStream()) {
            // What the HAL reports it did with a full-size still: some vendors
            // skip the sensor switch and return the binned readout in the
            // corner of the full-size buffer.
            std::string line = "CAMERA_FULL_SIZE_RESULT tag=" +
                               std::to_string(actions.frame->optimizedStillRequestId.value_or(0)) +
                               " timestampNs=" + std::to_string(actions.frame->timestampNs) +
                               " flashState=" + std::to_string(int(actions.frame->flashState));
            for (const auto& probe : gatePreset(deviceSession.stillGate()).resultProbes) {
                const auto value = deviceSession.vendorResultValue(result, probe.tag);
                line += " " + probe.tag + "=" + (value ? std::to_string(*value) : "missing");
                if (probe.alias == "seamlessMode") actions.frame->vendorSeamlessMode = value;
            }
            diag(line);
        }
        if (focusSweepOn) control.focusMotorPosition = deviceSession.vendorResultValue(result, "org.quic.camera.afData.lenspos");
        // X14U 50 MP shot: the viewfinder holds its last 12 MP frame while the shot's session runs.
        {
            const auto& context = actions.frame->cameraContext;
            const uint64_t pixels = context ? uint64_t(context->geometry.rawBufferWidth) * context->geometry.rawBufferHeight : 0;
            if (shotHandover().noteFrame(context ? context->cameraContextGeneration : 0, pixels)) {
                actions.frame->hidePreview = true;
                actions.frame->hiddenFeedsRing = true;
            }
        }
        // The pinned exposure / lens position goes out with the carry and is dropped with it (the 12 MP session's
        // repeating request would otherwise stay on the pin after the shot).
        if (const bool carrying = shotHandover().carrying(); carrying != carrySubmitted) {
            carrySubmitted = carrying;
            diag(std::string("SHOT50_REPEATING_REFRESH carry=") + (carrying ? "1" : "0") +
                 " sent=" + (submitRepeatingLocked() ? "1" : "0"));
        }
        if (const uint64_t ftag = flashFrameTag.load(std::memory_order_relaxed); ftag != 0) {
            const int32_t fs = actions.frame->flashState;
            const bool tagged = actions.frame->optimizedStillRequestId == ftag;
            // Only the still's own frame (still-capture intent): pre-flash frames report FIRED too (Dec 5 log).
            const bool lit = (fs == ACAMERA_FLASH_STATE_FIRED || fs == ACAMERA_FLASH_STATE_PARTIAL) &&
                             (tagged || actions.frame->captureIntent == ACAMERA_CONTROL_CAPTURE_INTENT_STILL_CAPTURE);
            if (lit) {
                actions.frame->optimizedStillRequestId = ftag;
                flashFrameTag.store(0, std::memory_order_relaxed);
                diag("CAMERA_FLASH_FRAME tag=" + std::to_string(ftag) + " lit=1 wasTagged=" + std::to_string(tagged ? 1 : 0) +
                     " flashState=" + std::to_string(fs) + " timestampNs=" + std::to_string(actions.frame->timestampNs));
            } else if (tagged) {
                if (std::chrono::steady_clock::now() < flashFrameDeadline) {
                    actions.frame->optimizedStillRequestId.reset();
                    diag("CAMERA_FLASH_FRAME tag=" + std::to_string(ftag) + " lit=0 skip=1 flashState=" + std::to_string(fs));
                } else {
                    flashFrameTag.store(0, std::memory_order_relaxed);
                    diag("CAMERA_FLASH_FRAME tag=" + std::to_string(ftag) + " lit=0 keep=1 flashState=" + std::to_string(fs));
                }
            } else if (std::chrono::steady_clock::now() >= flashFrameDeadline + std::chrono::milliseconds(1500)) {
                flashFrameTag.store(0, std::memory_order_relaxed);
                diag("CAMERA_FLASH_FRAME tag=" + std::to_string(ftag) + " expired=1");
            }
        }
        const uint64_t longTag = longExposureTag.load(std::memory_order_relaxed);
        // Freeze the viewfinder on the press until a single long frame is in,
        // and never show it (burst frames must reach the ZSL ring).
        if (longTag != 0 && longExposureHidesPreview.load(std::memory_order_relaxed)) actions.frame->hidePreview = true;
        if (const uint64_t tag = longTag; tag != 0 && actions.frame->optimizedStillRequestId == tag &&
                                              longExposureFramesLeft.fetch_sub(1, std::memory_order_relaxed) <= 1) {
            // Honored when the sensor reports the shutter and the frame took
            // about that long; a HAL that clamps returns early.
            const auto requested = longExposureNs.load(std::memory_order_relaxed);
            const auto elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(
                                       std::chrono::steady_clock::now() - longExposureSubmitted)
                                       .count();
            const bool honored = actions.frame->exposureTimeNs >= requested * 9 / 10 &&
                                 elapsedMs * 1'000'000LL >= requested * 8 / 10;
            diag("CAMERA_LONG_EXPOSURE_RESULT tag=" + std::to_string(tag) + " requestedNs=" + std::to_string(requested) +
                 " reportedNs=" + std::to_string(actions.frame->exposureTimeNs) +
                 " iso=" + std::to_string(actions.frame->sensitivity) + " elapsedMs=" + std::to_string(elapsedMs) +
                 " honored=" + std::to_string(honored ? 1 : 0));
            lastLongExposureHonored.store(honored ? 1 : 0, std::memory_order_relaxed);
            longExposureTag.store(0, std::memory_order_relaxed);
            longExposureStartMs.store(-1, std::memory_order_relaxed);
            longExposureSubmitMs.store(-1, std::memory_order_relaxed);
        }
        if (actions.fallbackToAuto) {
            control.exposureMode = ExposureControlMode::Auto;
            submitRepeatingLocked();
        }
        if (actions.expectedStillFocus && actions.frame->optimizedStillRequestId) {
            const auto observed = actions.frame->focusDistanceDiopters;
            const auto tag = *actions.frame->optimizedStillRequestId;
            diag("CAMERA_STILL_FOCUS_RESULT tag=" + std::to_string(tag) +
                 " requested=" + std::to_string(*actions.expectedStillFocus) +
                 " observed=" + (observed ? std::to_string(*observed) : "missing") +
                 " requestAfMode=" + std::to_string(actions.requestAfMode.value_or(255)) +
                 " resultAfMode=" + std::to_string(actions.resultAfMode.value_or(255)) +
                 " lensState=" + std::to_string(actions.resultLensState.value_or(255)));
            if (observed && !focusDistanceMatches(*observed, *actions.expectedStillFocus))
                diag("CAMERA_STILL_FOCUS_DIFFERENCE tag=" + std::to_string(tag) + " action=keep_frame");
        }
        if (!actions.optimizedStill) steerAfToFacesLocked();
        const auto& frame = *actions.frame;
        if (frame.sceneFlicker == ACAMERA_STATISTICS_SCENE_FLICKER_50HZ ||
            frame.sceneFlicker == ACAMERA_STATISTICS_SCENE_FLICKER_60HZ)
            lastSceneFlicker.store(frame.sceneFlicker, std::memory_order_relaxed);
        const bool autoSettled = frame.aeMode > ACAMERA_CONTROL_AE_MODE_OFF &&
            (frame.aeState == ACAMERA_CONTROL_AE_STATE_CONVERGED ||
             frame.aeState == ACAMERA_CONTROL_AE_STATE_LOCKED ||
             frame.aeState == ACAMERA_CONTROL_AE_STATE_FLASH_REQUIRED || frame.aeState < 0);
        lastAeState.store(frame.aeState, std::memory_order_relaxed);
        cameraAeRunning.store(frame.aeMode > ACAMERA_CONTROL_AE_MODE_OFF, std::memory_order_relaxed);
        const bool wasReady = sensitivityStartup.finished();
        syncSensitivityCacheLocked();
        const auto decision = sensitivityStartup.observe(frame, sensitivityProbeEligibleLocked(),
            results.sensitivityReportedPerRequest().has_value(), autoSettled, SensitivityProbeStartup::Clock::now());
        actions.frame->suppressPreview = decision.suppressPreview;
        if (decision.requestProbe && !probeSensitivityCoordinateLocked()) sensitivityStartup.submissionFailed();
        if (frame.optimizedStillRequestId == metadata::kSensitivityProbeRequestId)
            diag("CAMERA_SENSITIVITY_PROBE_RESULT requested=" + std::to_string(frame.requestedSensitivity.value_or(0)) +
                 " reported=" + std::to_string(frame.sensitivity) + " ratio=" +
                 std::to_string(results.sensitivityReportedPerRequest().value_or(0.0)));
        if (!wasReady && sensitivityStartup.finished())
            diag("CAMERA_CALIBRATION_PREVIEW_READY timeout=" + std::to_string(sensitivityStartup.timedOut()) +
                 " timestampNs=" + std::to_string(frame.timestampNs));
        farCheckFrameLocked(frame.timestampNs);
        lock.unlock();
        if (callbacks.submitMetadata) (void)callbacks.submitMetadata(*actions.frame);
        lock.lock();
        if (!active || callbackGeneration != deviceSession.generation()) return;
    }

    bool stillMetadataReady() {
        std::lock_guard<std::mutex> lock(mutex);
        return !fullSizeSequence.failed() && deviceSession.request() && deviceSession.session() &&
               deviceSession.cameraContext();
    }

    CameraControlState getControlState() const {
        std::lock_guard<std::mutex> lock(mutex);
        CameraControlState snapshot = control;
        snapshot.capabilities.profileError = profileError;
        snapshot.extendedSensitivityMax = extendedSensitivityMaxLocked();
        // Gain now in the frames: the manual ISO's past the sensor's (both locked), else rawr AE's.
        if (control.exposureMode == ExposureControlMode::Manual)
            snapshot.digitalGainEv = control.requestedExtendedSensitivity > 0 && control.capabilities.sensitivityMax > 0
                                         ? float(std::log2(double(control.requestedExtendedSensitivity) /
                                                           control.capabilities.sensitivityMax))
                                         : 0.0f;
        else
            snapshot.digitalGainEv = control.rawrAeActive ? rawrAeDigitalGainEv.load(std::memory_order_relaxed) : 0.0f;
        snapshot.rawrAeRequestIso = control.rawrAeActive ? rawrAeRequestIso.load(std::memory_order_relaxed) : 0;
        // AF-L held by distance: AF is off, so no AF result ever refreshes it; its state is the lock's own, never
        // stale (Dec 19: dropping it showed the AF-L square pulsing orange while the lens held).
        if (!control.afLockHoldDiopters && !control.afLockInPlace &&
            (control.focusObservedEpoch != control.focusEpoch || control.focusObservedAtMs <= 0 ||
             monotonicMs() - control.focusObservedAtMs > 1500))
            snapshot.afState.reset();
        snapshot.videoMode = cadencePolicy.videoMode();
        snapshot.videoPreviewFps = cadencePolicy.videoFps();
        if (const auto deferred = deferredCaptureExposureLocked()) {
            snapshot.deferredCaptureExposureNs = deferred->exposureTimeNs;
            const double ratio = results.sensitivityReportedPerRequest().value_or(1.0);
            snapshot.deferredCaptureReportedSensitivity = int32_t(std::llround(deferred->sensitivity * ratio));
        }
        snapshot.fullSizeCaptureSerial = fullSizeCaptureSerial;
        snapshot.fullSizeLastExposureTimestamp = fullSizeSequence.failed() ? 0 : fullSizeLastExposureTimestamp;
        const auto exposureEnd = longExposureEndMs.load(std::memory_order_relaxed);
        snapshot.fullSizeExposurePending = !fullSizeSequence.failed() &&
            ((fullSizeSequence.busy() && (exposureEnd < 0 || monotonicMs() < exposureEnd)) ||
             fullSizeMoreExposures);
        snapshot.longExposureNs = longExposureNs.load(std::memory_order_relaxed);
        snapshot.longExposureStartMs = longExposureStartMs.load(std::memory_order_relaxed);
        snapshot.longExposureTotalMs = longExposureTotalMs.load(std::memory_order_relaxed);
        // Exposure over: the frame is in the sensor's hands no longer; the
        // result (and the viewfinder freeze) may still be on its way.
        if (const int64_t end = longExposureEndMs.load(std::memory_order_relaxed); end >= 0 && monotonicMs() >= end)
            snapshot.longExposureStartMs = -1;
        snapshot.lastLongExposureHonored = lastLongExposureHonored.load(std::memory_order_relaxed);
        snapshot.requestedShutterAngleDegrees = cadencePolicy.shutterAngle();
        snapshot.shutterAngleChoices = cadencePolicy.shutterChoices(control.capabilities.exposureTimeMinNs,
                                                                    control.capabilities.exposureTimeMaxNs);
        publishWhiteBalanceEstimate(snapshot);
        return snapshot;
    }

    bool setExposureModeValue(ExposureControlMode mode) {
        std::lock_guard<std::mutex> lock(mutex);
        if (mode == ExposureControlMode::Manual && !control.capabilities.manualExposureSupported) {
            diag("CAMERA_CONTROL_REQUEST exposureMode=M rejected=unsupported");
            return false;
        }
        if (mode == ExposureControlMode::ShutterPriority && !control.capabilities.shutterPrioritySupported) {
            diag("CAMERA_CONTROL_REQUEST exposureMode=S rejected=unsupported");
            return false;
        }
        if (mode == ExposureControlMode::IsoPriority && !control.capabilities.isoPrioritySupported) {
            diag("CAMERA_CONTROL_REQUEST exposureMode=I rejected=unsupported");
            return false;
        }
        const auto sensitivityReportedPerRequest = results.sensitivityReportedPerRequest();
        if (mode != ExposureControlMode::Auto && control.exposureMode != mode) {
            // Seed application-owned axes from the most recently applied exposure.
            // Shutter is already in one coordinate. Sensitivity may not be: a
            // vendor sensor mode (e.g. DCG) can report roughly 8x the request coordinate, so convert it through the
            // provenance-learned ratio instead of copying CaptureResult ISO verbatim.
            // An axis the previous mode already owned keeps the user's value:
            // past the viewfinder cap the applied shutter is the cap, not theirs.
            const auto previous = control.exposureMode;
            const bool ownedShutter =
                previous == ExposureControlMode::Manual || previous == ExposureControlMode::ShutterPriority;
            const bool ownedIso = previous == ExposureControlMode::Manual || previous == ExposureControlMode::IsoPriority;
            if (control.appliedExposureTimeNs && !ownedShutter) {
                control.requestedExposureTimeNs =
                    std::clamp(*control.appliedExposureTimeNs, control.capabilities.exposureTimeMinNs,
                               control.capabilities.exposureTimeMaxNs);
            }
            if ((mode == ExposureControlMode::Manual || mode == ExposureControlMode::IsoPriority) &&
                control.appliedSensitivity && !ownedIso) {
                control.requestedExtendedSensitivity = 0;  // seeded from the frame's real ISO
                if (sensitivityReportedPerRequest && *sensitivityReportedPerRequest > 0.0) {
                    const auto inferredRequestSensitivity = static_cast<int32_t>(std::llround(
                        static_cast<double>(*control.appliedSensitivity) / *sensitivityReportedPerRequest));
                    control.requestedSensitivity =
                        std::clamp(inferredRequestSensitivity, control.capabilities.sensitivityMin,
                                   control.capabilities.sensitivityMax);
                    diag("CAMERA_SENSITIVITY_COORDINATE_SEED reported=" + std::to_string(*control.appliedSensitivity) +
                         " request=" + std::to_string(control.requestedSensitivity) +
                         " reportedPerRequest=" + std::to_string(*sensitivityReportedPerRequest));
                } else if (!deviceSession.sensorModeOverridden()) {
                    control.requestedSensitivity =
                        std::clamp(*control.appliedSensitivity, control.capabilities.sensitivityMin,
                                   control.capabilities.sensitivityMax);
                } else {
                    diag("CAMERA_SENSITIVITY_COORDINATE_SEED retainedRequest=" +
                         std::to_string(control.requestedSensitivity) + " reported=" +
                         std::to_string(*control.appliedSensitivity) + " reportedPerRequest=unavailable sensorModeKeys=on");
                }
                // rawr AE's digital gain comes along: without it M started up to 4 EV darker in DCG (ISO 800 alone),
                // and with it a pano set, a timed burst or an M chosen in low light.
                const double gainEv = control.rawrAeActive ? double(rawrAeDigitalGainEv.load(std::memory_order_relaxed)) : 0.0;
                const int32_t wanted =
                    rawrcam::color::rawr_ae::takeoverIso(control.requestedSensitivity, gainEv, extendedSensitivityMaxLocked());
                if (wanted != control.requestedSensitivity) {
                    control.requestedSensitivity = std::min(wanted, control.capabilities.sensitivityMax);
                    control.requestedExtendedSensitivity = wanted > control.capabilities.sensitivityMax ? wanted : 0;
                    diag("CAMERA_SENSITIVITY_TAKEOVER gainEv=" + std::to_string(gainEv) +
                         " request=" + std::to_string(control.requestedSensitivity) +
                         " extended=" + std::to_string(control.requestedExtendedSensitivity));
                }
            }
        }
        control.exposureMode = mode;
        if (mode != ExposureControlMode::Auto) control.spotAeActive = false;
        if (mode == ExposureControlMode::Manual || mode == ExposureControlMode::ShutterPriority) {
            cadencePolicy.bindShutter(control.requestedExposureTimeNs, control.capabilities.exposureTimeMinNs,
                                      control.capabilities.exposureTimeMaxNs);
            applyHeldShutterLocked();
        }
        const char* modeName = mode == ExposureControlMode::Manual            ? "M"
                               : mode == ExposureControlMode::ShutterPriority ? "S"
                               : mode == ExposureControlMode::IsoPriority     ? "I"
                                                                              : "A";
        diag(std::string("CAMERA_CONTROL_REQUEST exposureMode=") + modeName);
        submitRepeatingLocked();
        return true;
    }
    void setManualExposure(int64_t value) {
        std::lock_guard<std::mutex> lock(mutex);
        cadencePolicy.clearShutterAngle();
        control.requestedExposureTimeNs = cadencePolicy.heldExposure(value, control.capabilities.exposureTimeMinNs,
                                                                     control.capabilities.exposureTimeMaxNs);
        diag("CAMERA_CONTROL_REQUEST shutterNs=" + std::to_string(control.requestedExposureTimeNs));
        submitRepeatingLocked();
    }
    // Dec 15: the ruler continues past the sensor's highest ISO by the Digital Gain setting (Maximum: +4 EV).
    int32_t extendedSensitivityMaxLocked() const {
        const int32_t sensorMax = control.capabilities.sensitivityMax;
        if (sensorMax <= 0 || !rawrAeConfig.enabled) return sensorMax;
        // DCG (Dec 24): 2 EV more, so DCG reaches the ISO the normal mode does (800 + 4 EV = 3200 + 2 EV).
        const float ev = std::clamp(rawrAeConfig.maxDigitalGainEv, 0.0f, 4.0f) + (control.capabilities.dcg ? 2.0f : 0.0f);
        return int32_t(std::lround(double(sensorMax) * std::exp2(double(ev))));
    }
    void setManualIso(int32_t value) {
        std::lock_guard<std::mutex> lock(mutex);
        if (control.capabilities.sensitivityMax > 0) {
            control.requestedSensitivity =
                std::clamp(value, control.capabilities.sensitivityMin, control.capabilities.sensitivityMax);
            const int32_t extendedMax = extendedSensitivityMaxLocked();
            control.requestedExtendedSensitivity =
                value > control.capabilities.sensitivityMax ? std::min(value, extendedMax) : 0;
        }
        diag("CAMERA_CONTROL_REQUEST sensitivity=" + std::to_string(control.requestedSensitivity) +
             (control.requestedExtendedSensitivity ? " extended=" + std::to_string(control.requestedExtendedSensitivity)
                                                   : std::string()));
        submitRepeatingLocked();
    }
    void setEvSteps(int32_t value) {
        std::lock_guard<std::mutex> lock(mutex);
        control.requestedEvSteps = std::clamp(value, control.capabilities.evMinSteps, control.capabilities.evMaxSteps);
        diag("CAMERA_CONTROL_REQUEST evSteps=" + std::to_string(control.requestedEvSteps));
        submitRepeatingLocked();
    }
    float evStepEvLocked() const {
        const auto& caps = control.capabilities;
        return caps.evStepDenominator > 0 && caps.evStepNumerator > 0
                   ? float(caps.evStepNumerator) / float(caps.evStepDenominator)
                   : 0.0f;
    }
    bool setWhiteBalanceModeValue(WhiteBalanceControlMode mode, int64_t requestId) {
        std::lock_guard<std::mutex> lock(mutex);
        const bool accepted = requestWhiteBalanceMode(control, mode, requestId);
        diag("CAMERA_CONTROL_REQUEST wbMode=" + std::to_string(static_cast<int>(mode)) +
             " accepted=" + (accepted ? "true" : "false"));
        if (accepted) submitRepeatingLocked();
        return accepted;
    }
    void setWhiteBalanceTempTint(int32_t temperatureK, int32_t tint, int32_t editedAxes, int64_t requestId) {
        std::lock_guard<std::mutex> lock(mutex);
        const bool accepted = requestWhiteBalanceTempTint(control, temperatureK, tint, editedAxes, requestId);
        diag("CAMERA_CONTROL_REQUEST wbTempK=" + std::to_string(control.requestedWhiteBalanceTemperatureK) +
             " wbTint=" + std::to_string(control.requestedWhiteBalanceTint) +
             " accepted=" + (accepted ? "true" : "false"));
        if (accepted) submitRepeatingLocked();
    }
    void setWhiteBalanceLockedValue(int32_t temperatureK, int32_t tint, int64_t requestId) {
        std::lock_guard<std::mutex> lock(mutex);
        const bool accepted = requestWhiteBalanceLocked(control, temperatureK, tint, requestId);
        diag("CAMERA_CONTROL_REQUEST wbLocked tempK=" + std::to_string(control.requestedWhiteBalanceTemperatureK) +
             " tint=" + std::to_string(control.requestedWhiteBalanceTint) +
             " accepted=" + (accepted ? "true" : "false"));
        if (accepted) submitRepeatingLocked();
    }
    void applyAePriorityPreferenceLocked() {
        // rawr AE solves S/I itself wherever the sensor takes manual exposure,
        // once the request ISO coordinate is known (calibrated when keys apply).
        const bool coordinateKnown =
            results.sensitivityReportedPerRequest().has_value() || !deviceSession.sensorModeOverridden();
        const bool rawrPriority =
            rawrAeConfig.enabled && control.capabilities.manualExposureSupported && coordinateKnown;
        control.capabilities.shutterPrioritySupported = (halShutterPriority || rawrPriority) && !aePriorityDisabledPreference;
        control.capabilities.isoPrioritySupported = (halIsoPriority || rawrPriority) && !aePriorityDisabledPreference;
        control.capabilities.halShutterPrioritySupported = halShutterPriority && !aePriorityDisabledPreference;
        control.capabilities.halIsoPrioritySupported = halIsoPriority && !aePriorityDisabledPreference;
    }
    void setAePriorityDisabledValue(bool disabled) {
        std::lock_guard<std::mutex> lock(mutex);
        if (aePriorityDisabledPreference == disabled) return;
        aePriorityDisabledPreference = disabled;
        applyAePriorityPreferenceLocked();
        // A running S/I mode the HAL may no longer own drops to Auto, as on restore.
        const bool priorityMode = control.exposureMode == ExposureControlMode::ShutterPriority ||
                                  control.exposureMode == ExposureControlMode::IsoPriority;
        if (disabled && priorityMode) control.exposureMode = ExposureControlMode::Auto;
        diag(std::string("CAMERA_AE_PRIORITY_PREFERENCE disabled=") + (disabled ? "true" : "false"));
        submitRepeatingLocked();
    }
    void setFaceDetectionEnabledValue(bool enabled) {
        std::lock_guard<std::mutex> lock(mutex);
        if (faceDetectionPreference == enabled) return;
        faceDetectionPreference = enabled;
        control.faceDetectionEnabled = enabled;
        if (!enabled) control.faceDetections.clear();
        diag(std::string("CAMERA_FACE_DETECTION enabled=") + (enabled ? "true" : "false"));
        submitRepeatingLocked();
    }
    void setOisEnabledValue(bool enabled) {
        std::lock_guard<std::mutex> lock(mutex);
        oisEnabledPreference = enabled;
        control.oisEnabled = enabled;
        diag(std::string("CAMERA_OIS_PREFERENCE enabled=") + (enabled ? "true" : "false") +
             " supported=" + (control.capabilities.oisSupported ? "true" : "false"));
        submitRepeatingLocked();
    }

    void setAntibandingModeValue(uint8_t mode) {
        std::lock_guard<std::mutex> lock(mutex);
        if (mode > 3) mode = ACAMERA_CONTROL_AE_ANTIBANDING_MODE_AUTO;
        if (antibandingPreference == mode) return;
        antibandingPreference = mode;
        control.requestedAntibandingMode = mode;
        diag("CAMERA_ANTIBANDING_PREFERENCE mode=" + std::to_string(mode));
        submitRepeatingLocked();
    }
    bool updatePreviewFloorLocked() {
        if (cadencePolicy.recording()) return false;
        const auto fps = std::clamp(cadencePolicy.previewFloor(), 5, 30);
        if (autoMinFpsPreference == fps) return false;
        autoMinFpsPreference = fps;
        control.autoMinFps = fps;
        diag("CAMERA_AUTO_MIN_FPS_PREFERENCE fps=" + std::to_string(fps));
        return true;
    }
    void setAutoMinFpsValue(int fps) {
        std::lock_guard<std::mutex> lock(mutex);
        cadencePolicy.setPhotoFloor(fps);
        if (updatePreviewFloorLocked()) submitRepeatingLocked();
    }
    bool holdsShutter() const {
        return control.exposureMode == ExposureControlMode::Manual ||
               control.exposureMode == ExposureControlMode::ShutterPriority;
    }
    void applyHeldShutterLocked() {
        if (!holdsShutter()) return;
        control.requestedExposureTimeNs =
            cadencePolicy.resolveHeldExposure(control.requestedExposureTimeNs, control.capabilities.exposureTimeMinNs,
                                              control.capabilities.exposureTimeMaxNs);
    }
    void setVideoModeValue(bool video, int fps) {
        std::unique_lock<std::mutex> lock(mutex);
        const auto sanitizedFps = fps > 0 ? fps : 30;
        if (cadencePolicy.videoMode() == video && cadencePolicy.videoFps() == sanitizedFps) return;
        const bool enteringVideo = video && !cadencePolicy.videoMode();
        // X14U test: 60 fps needs the session itself configured at 60 (see CameraRequestCadence.h).
        const bool capable = control.capabilities.sixtyFpsCapable();
        const bool wasSixty = capable && cadencePolicy.videoMode() && cadencePolicy.videoFps() == 60;
        const bool sixty = capable && video && sanitizedFps == 60;
        cadencePolicy.setVideoMode(video, fps);
        rawrcam::video::videoModeFps().store(video ? sanitizedFps : 0, std::memory_order_relaxed);
        control.videoMode = cadencePolicy.videoMode();
        control.videoPreviewFps = cadencePolicy.videoFps();
        if (enteringVideo) {
            // Test switch (CameraControlTypes.h): unset or 1 = on, 0 = off.
            char value[PROP_VALUE_MAX] = {};
            const bool off = __system_property_get("debug.rawr.idle_fixed_fps", value) > 0 && value[0] == '0';
            control.idleAtRecordingFps = !off;
            diag(std::string("CAMERA_IDLE_FIXED_FPS ") + (off ? "off" : "on"));
        }
        if (enteringVideo)
            cadencePolicy.bindShutter(control.requestedExposureTimeNs, control.capabilities.exposureTimeMinNs,
                                      control.capabilities.exposureTimeMaxNs);
        updatePreviewFloorLocked();
        applyHeldShutterLocked();
        control.videoCadence = control.videoMode;
        const bool restart = wasSixty != sixty && active && !starting;
        // The lens profile for the new mode follows within some 50 ms and mostly brings a new session (setProfile).
        // `adb shell setprop debug.rawr.cadence_hold 0` = at once, as before.
        if (active && !starting) {
            cadenceHoldUntilMs = monotonicMs() + kCadenceHoldMs;
            if (restart) cadenceRestart = "CAMERA_SIXTY_FPS_RESTART";
            if (!deviceSession.session() || systemProperty("debug.rawr.cadence_hold") == "0") releaseCadenceHoldLocked(lock);
        } else {
            submitRepeatingLocked();
        }
        if (!video) restartForSensitivityCalibrationLocked(lock);
    }
    void setShutterAngle(double degrees) {
        std::lock_guard<std::mutex> lock(mutex);
        if (!holdsShutter() || !cadencePolicy.selectShutterAngle(degrees, control.capabilities.exposureTimeMinNs,
                                                                 control.capabilities.exposureTimeMaxNs))
            return;
        applyHeldShutterLocked();
        diag("CAMERA_CONTROL_REQUEST shutterAngle=" + std::to_string(degrees) +
             " shutterNs=" + std::to_string(control.requestedExposureTimeNs));
        submitRepeatingLocked();
    }
    bool setRecordingFpsValue(int fps) {
        std::lock_guard<std::mutex> lock(mutex);
        if (fps == 0) {
            recordingFpsPreference = 0;
            control.recordingFps = 0;
            cadencePolicy.setRecordingFps(0);
            updatePreviewFloorLocked();
            applyHeldShutterLocked();
            if (deviceSession.session()) (void)submitRepeatingLocked();
            return true;
        }
        // X14U test: no HAL advertises a 60/60 AE range here, but with AE off (rawr AE or M) the
        // frame duration alone sets the cadence, so 60 is let through and the RAW stream decides.
        if (fps < 1 || control.capabilities.exposureTimeMinNs > 1'000'000'000LL / fps ||
            ((fps != 60 || !control.capabilities.sixtyFpsCapable()) &&
             !std::any_of(control.capabilities.aeTargetFpsRanges.begin(), control.capabilities.aeTargetFpsRanges.end(),
                          [fps](const auto& range) { return range[0] == fps && range[1] == fps; }))) {
            diag("CAMERA_RECORDING_FPS_UNSUPPORTED fps=" + std::to_string(fps));
            return false;
        }
        if (recordingFpsPreference == fps) return true;
        if (cadenceRestart) return false;  // its session comes first; the caller asks again
        cadenceHoldUntilMs = 0;
        const int previous = recordingFpsPreference;
        const auto previousCadence = cadencePolicy;
        const auto previousExposure = control.requestedExposureTimeNs;
        recordingFpsPreference = fps;
        control.recordingFps = fps;
        cadencePolicy.setRecordingFps(fps);
        applyHeldShutterLocked();
        diag("CAMERA_RECORDING_FPS fps=" + std::to_string(fps));
        if (submitRepeatingLocked()) return true;
        recordingFpsPreference = previous;
        control.recordingFps = previous;
        cadencePolicy = previousCadence;
        control.requestedExposureTimeNs = previousExposure;
        (void)submitRepeatingLocked();
        return false;
    }
    void setSpotMeteringTarget(float nx, float ny, bool active) {
        std::lock_guard<std::mutex> lock(mutex);
        if (!spotMetering.requestTarget(control, active, {nx, ny})) return;
        const auto point = spotMetering.point();
        if (active) {
            diag("CAMERA_AE_REGION_REQUEST active=true source=" + std::to_string(point.x) + "," +
                 std::to_string(point.y) + " maxRegions=" + std::to_string(control.capabilities.maxAeRegions));
        } else
            diag("CAMERA_AE_REGION_REQUEST active=false");
        submitRepeatingLocked();
    }

    bool setFocusModeValue(FocusControlMode mode, uint64_t requestId) {
        std::lock_guard<std::mutex> lock(mutex);
        if (fullSizeSequence.busy() || retainFullSizeFocus) {
            pendingFocusMode = [this, mode, requestId] { setFocusModeValue(mode, requestId); };
            pendingFocus = {};
            return true;
        }
        if (!focusControls.requestMode(control, mode, requestId)) return false;
        diag("CAMERA_CONTROL_REQUEST focusMode=" + std::to_string(static_cast<int>(mode)));
        if (mode == FocusControlMode::Continuous && !control.focusRests)
            diag("CAMERA_CONTROL_REQUEST tapAfCleared reason=focus_mode_continuous");
        submitRepeatingLocked();
        return true;
    }
    void setManualFocus(float normalized, uint64_t requestId) {
        std::lock_guard<std::mutex> lock(mutex);
        if (fullSizeSequence.busy() || retainFullSizeFocus) {
            pendingFocusMode = [this, normalized, requestId] { setManualFocus(normalized, requestId); };
            pendingFocus = {};
            return;
        }
        if (!focusControls.requestManualFocus(control, normalized, requestId)) return;
        diag("CAMERA_CONTROL_REQUEST manualFocusNormalized=" + std::to_string(control.requestedManualFocusNormalized));
        submitRepeatingLocked();
    }
    // X14U Focus check (Dec 29): on = the motor's position is read from the results; with a distance the lens goes there
    // (AF off), without one the focus mode has it.
    void setFocusSweep(bool on, std::optional<float> diopters) {
        std::lock_guard<std::mutex> lock(mutex);
        focusSweepOn = on;
        if (!on) control.focusMotorPosition.reset();
        control.focusSweepDiopters = on ? diopters : std::nullopt;
        if (deviceSession.request() && deviceSession.session()) submitRepeatingLocked();
    }
    void clearTapAf(uint64_t requestId) {
        std::lock_guard<std::mutex> lock(mutex);
        if (fullSizeSequence.busy() || retainFullSizeFocus) {
            pendingFocus = [this, requestId] { clearTapAf(requestId); };
            return;
        }
        // X14U flash (Dec 5, user: "tap to focus breaks exposure"): the tap's AE / AF regions stay until the flash
        // still is taken. Dropping them between the precapture and the still left the camera at its ambient exposure
        // with the full flash on top (1x 1/17 s ISO 3200, 5x 1/14 s ISO 1113: clipped).
        if (flashHoldsTapLocked()) {
            pendingFocus = [this, requestId] { clearTapAf(requestId); };
            return;
        }
        control.focusRequestId = std::max(control.focusRequestId, requestId);
        // A held tap stays until the next tap: returning to continuous AF after
        // a tap scan crashes the vivo provider (the lens switch sends this clear).
        if (control.capabilities.tapAfHoldsUntilNextTap && control.tapAfActive) {
            diag("CAMERA_CONTROL_REQUEST tapAfClearSkipped reason=held_until_next_tap");
            return;
        }
        focusControls.clearTap(control);
        if (deviceSession.request() && deviceSession.session()) {
            diag("CAMERA_CONTROL_REQUEST tapAfCleared reason=explicit_clear");
            submitRepeatingLocked();
        }
    }
    bool rawrAeEligibleLocked() const {
        const bool coordinateKnown =
            results.sensitivityReportedPerRequest().has_value() || !deviceSession.sensorModeOverridden();
        return rawrAeExpectedLocked() && coordinateKnown && deviceSession.request() && deviceSession.session();
    }
    bool rawrAeExpectedLocked() const {
        const bool rawrMode = control.exposureMode == ExposureControlMode::Auto ||
                              control.exposureMode == ExposureControlMode::ShutterPriority ||
                              control.exposureMode == ExposureControlMode::IsoPriority;
        // X14U flash auto / on: the camera's own flash AE runs (Dec 5 log: rawr AE stayed engaged beside it and the
        // 0.5x / 3x viewfinders pumped).
        const bool flashAe = control.flashMode == 1 || control.flashMode == 2;
        return rawrAeConfig.enabled && rawrMode && !flashAe &&
               control.capabilities.manualExposureSupported && control.capabilities.sensitivityMax > 0;
    }
    void publishRawrAeContextLocked(bool engaged) {
        NativeCameraController::RawrAeContext c;
        c.engaged = engaged;
        c.expected = rawrAeExpectedLocked();
        c.config = rawrAeConfig;
        // DCG (Dec 24, user: option 1): the digital gain limit is 2 EV higher, so DCG photos reach today's brightness
        // (800 + 4 EV at the default +2) now that rawr AE knows the real 800 instead of the camera quietly capping it.
        if (control.capabilities.dcg) c.config.maxDigitalGainEv = std::min(16.0f, c.config.maxDigitalGainEv + 2.0f);
        c.mode = control.exposureMode == ExposureControlMode::ShutterPriority ? 1
                 : control.exposureMode == ExposureControlMode::IsoPriority   ? 2
                                                                              : 0;
        c.lockedShutterNs = control.requestedExposureTimeNs;
        c.lockedIso = control.requestedExtendedSensitivity > 0 ? control.requestedExtendedSensitivity
                                                               : control.requestedSensitivity;
        const auto& caps = control.capabilities;
        const int32_t sensorIsoMin = std::max(1, caps.sensitivityMin);
        const int32_t sensorIsoMax = std::max(sensorIsoMin, caps.sensitivityMax);
        const auto& context = deviceSession.cameraContext();
        // Extended ISO (lens profile opt-in) is the sensor's real gain by assertion.
        const int32_t analog = caps.sensitivityMax > caps.advertisedSensitivityMax ? sensorIsoMax
                               : context && context->maxAnalogSensitivity > 0
                                   ? std::clamp(context->maxAnalogSensitivity, sensorIsoMin, sensorIsoMax)
                                   : sensorIsoMax;
        c.isoMin = rawrAeConfig.isoMin > 0 ? std::clamp(rawrAeConfig.isoMin, sensorIsoMin, sensorIsoMax) : sensorIsoMin;
        c.isoMax = rawrAeConfig.isoMax > 0 ? std::clamp(rawrAeConfig.isoMax, c.isoMin, sensorIsoMax) : sensorIsoMax;
        c.isoAnalogMax = std::clamp(analog, c.isoMin, c.isoMax);
        c.shutterMinNs = std::max<int64_t>(1, caps.exposureTimeMinNs);
        // Video: never longer than the frame, starting from a 180 degree shutter.
        c.video = cadencePolicy.videoMode() || control.recordingFps > 0;
        const int videoFps = control.recordingFps > 0 ? control.recordingFps : cadencePolicy.videoFps();
        const int64_t framePeriodNs = c.video && videoFps > 0 ? 1'000'000'000LL / videoFps : 0;
        int64_t sensorShutterMax = std::max(c.shutterMinNs, caps.exposureTimeMaxNs);
        if (framePeriodNs > 0) sensorShutterMax = std::clamp(framePeriodNs, c.shutterMinNs, sensorShutterMax);
        // Longer S shutters run only on capture (ViewfinderExposure.h).
        sensorShutterMax = std::clamp(kViewfinderShutterMaxNs, c.shutterMinNs, sensorShutterMax);
        c.sensorShutterMaxNs = sensorShutterMax;
        int64_t ceiling = rawrAeConfig.shutterMaxNs;
        if (framePeriodNs > 0) {
            ceiling = ceiling > 0 ? std::min(ceiling, framePeriodNs) : framePeriodNs;
        } else if (ceiling <= 0) {
            // Handheld ceiling (OIS keeps 1/15 s sharp). Auto Minimum FPS is the
            // camera AE's ceiling only; rawr AE's is Longest Shutter.
            ceiling = kLongFrameMaxNs;
        }
        c.shutterMaxNs = std::clamp(ceiling, c.shutterMinNs, sensorShutterMax);
        const int64_t start = framePeriodNs > 0                ? framePeriodNs / 2
                              : rawrAeConfig.shutterStartNs > 0 ? rawrAeConfig.shutterStartNs
                                                                : 33'333'333;
        c.shutterStartNs = std::clamp<int64_t>(start, c.shutterMinNs, c.shutterMaxNs);
        const uint8_t banding = antibandingPreference;
        const int32_t mains = banding == ACAMERA_CONTROL_AE_ANTIBANDING_MODE_50HZ   ? 1
                              : banding == ACAMERA_CONTROL_AE_ANTIBANDING_MODE_60HZ ? 2
                              : banding == ACAMERA_CONTROL_AE_ANTIBANDING_MODE_AUTO
                                  ? lastSceneFlicker.load(std::memory_order_relaxed)
                                  : 0;
        c.flickerPeriodNs = mains == 1 ? 10'000'000 : mains == 2 ? 8'333'333 : 0;
        // Dec 16 (user: 5x slowest 1/60, stuck at 1/100 with digital gain): shutters snap down to whole mains
        // periods, so a stills ceiling between two periods lost almost a whole one (1/60 at 50 Hz -> 10 ms). The
        // ceiling rounds to the nearest period instead (1/60 -> 1/50 at 50 Hz, +0.26 EV at most; 1/30 -> 30 ms;
        // 1/15 -> 70 ms); video keeps its frame-time ceiling.
        if (!c.video && c.flickerPeriodNs > 0 && c.shutterMaxNs >= c.flickerPeriodNs) {
            const int64_t periods = std::llround(double(c.shutterMaxNs) / double(c.flickerPeriodNs));
            c.shutterMaxNs = std::clamp<int64_t>(std::max<int64_t>(1, periods) * c.flickerPeriodNs, c.shutterMinNs,
                                                 sensorShutterMax);
            c.shutterStartNs = std::min(c.shutterStartNs, c.shutterMaxNs);
        }
        c.userEv = float(std::clamp(control.requestedEvSteps, caps.evMinSteps, caps.evMaxSteps)) * evStepEvLocked();
        c.reportedPerRequest = results.sensitivityReportedPerRequest().value_or(0.0);
        c.seedGeneration = rawrAeSeeded && control.rawrAeActive ? deviceSession.generation() : 0;
        c.seedShownLog = rawrAeSeedShownLog;
        c.manualActive = control.exposureMode == ExposureControlMode::Manual;
        c.manualExposureNs = control.requestedExposureTimeNs;
        c.manualIso = control.requestedExtendedSensitivity > 0 ? control.requestedExtendedSensitivity
                                                               : control.requestedSensitivity;
        c.spotActive = control.spotAeActive && control.exposureMode == ExposureControlMode::Auto;
        c.spotX = spotMetering.point().x;
        c.spotY = spotMetering.point().y;
        // rawr AE's matrix meter weights the AF area; a face's only with "Expose for faces" on.
        if (const auto& af = focusControls.afRegion(); af && deviceSession.cameraContext() &&
            (!focusControls.steeringFaces() || faceOptions().exposure.load(std::memory_order_relaxed)))
            c.focusArea = normalizedRegion(deviceSession.cameraContext()->geometry, *af);
        std::lock_guard<std::mutex> published(rawrAeContextMutex);
        rawrAePublished = c;
    }
    // The viewfinder's limits for a carried-over exposure: in video the frame's time, the camera's ISO range.
    RawrAeSeedLimits rawrAeSeedLimitsLocked() const {
        const auto& caps = control.capabilities;
        const int videoFps = cadencePolicy.videoMode() ? cadencePolicy.videoFps() : 0;
        const int64_t longest = videoFps > 0 ? std::min<int64_t>(1'000'000'000LL / videoFps, kViewfinderShutterMaxNs)
                                             : kViewfinderShutterMaxNs;
        return {caps.sensitivityMin, caps.sensitivityMax, caps.exposureTimeMinNs, longest};
    }
    // X14U (Dec 27): the camera's own AE has been running and rawr AE has its first pair. Its AE goes off at the very
    // exposure it runs; rawr AE's own follows a moment later (RawrAeSeed.h). Only where the restart shows (DCG, 50 MP,
    // aperture): behind the blur rawr AE takes over at once, and the blur waits for it (gViewfinderFramesSettled).
    // `debug.rawr.ae_takeover 0` = always at once.
    bool takeOverCameraAeLocked() {
        if (!rawrAeTakeover || control.rawrAeActive || !cameraAeRunning.load(std::memory_order_relaxed) ||
            systemProperty("debug.rawr.ae_takeover") == "0")
            return false;
        const auto pair = takeoverPair(control.appliedExposureTimeNs.value_or(0), control.appliedSensitivity.value_or(0),
                                       results.sensitivityReportedPerRequest().value_or(0.0), rawrAeSeedLimitsLocked());
        if (!pair) return false;
        control.rawrAeActive = true;
        control.rawrAeExposureTimeNs = pair->shutterNs;
        control.rawrAeSensitivity = pair->iso;
        rawrAeSeeded = false;
        rawrAeHoldUntilMs = monotonicMs() + kTakeoverHoldMs;
        rawrAePending.store(0, std::memory_order_relaxed);
        diag("CAMERA_RAWR_AE_TAKEOVER iso=" + std::to_string(pair->iso) + " shutterNs=" + std::to_string(pair->shutterNs));
        submitRepeatingLocked();
        return true;
    }
    void applyRawrAeLocked() {
        // rawr S/I appear once the session's ISO coordinate is known.
        applyAePriorityPreferenceLocked();
        control.videoMode = control.videoCadence = cadencePolicy.videoMode();
        control.videoPreviewFps = cadencePolicy.videoFps();
        const bool eligible = rawrAeEligibleLocked();
        publishRawrAeContextLocked(eligible);
        // X14U (Dec 2): just after a live aperture change, keep the scaled pair (see setProfile).
        if (control.rawrAeActive && monotonicMs() < rawrAeHoldUntilMs) {
            rawrAePending.store(0, std::memory_order_relaxed);
            return;
        }
        const uint64_t pending = rawrAePending.load(std::memory_order_relaxed);
        // Dec 28: nor back to the camera's AE between the hold's end and the first pair solved after it.
        if (pending == 0 && eligible && control.rawrAeActive && monotonicMs() < rawrAeHoldUntilMs + 1'000) return;
        const auto exposure = static_cast<int64_t>(pending >> 24);
        const auto sensitivity = static_cast<int32_t>(pending & 0xFFFFFFu);
        const bool want = eligible && exposure > 0 && sensitivity > 0;
        // A pair solved before eligibility was lost is stale when it returns.
        if (!eligible) rawrAePending.store(0, std::memory_order_relaxed);
        if (!want) {
            // X14U: a pair seeded from the previous lens holds until this lens's first solved pair, also while the new
            // session or its ISO coordinate isn't known yet (not while rawr AE stops applying: mode, flash, switch).
            if (rawrAeSeeded && control.rawrAeActive && rawrAeConfig.enabled &&
                control.exposureMode != ExposureControlMode::Manual && control.flashMode != 1 && control.flashMode != 2)
                return;
            rawrAeSeeded = false;
            if (control.rawrAeActive) {
                control.rawrAeActive = false;
                diag("CAMERA_RAWR_AE active=false");
                if (deviceSession.request() && deviceSession.session()) submitRepeatingLocked();
            }
            return;
        }
        if (takeOverCameraAeLocked()) return;
        lastRawrAeMs = monotonicMs();
        if (control.rawrAeActive && control.rawrAeExposureTimeNs == exposure && control.rawrAeSensitivity == sensitivity) {
            rawrAeSeeded = false;
            return;
        }
        if (!control.rawrAeActive || rawrAeSeeded) diag("CAMERA_RAWR_AE active=true");
        rawrAeSeeded = false;
        lastRawrAeExposureNs = exposure;
        lastRawrAeSensitivity = sensitivity;
        control.rawrAeActive = true;
        control.rawrAeExposureTimeNs = exposure;
        control.rawrAeSensitivity = sensitivity;
        submitRepeatingLocked();
    }
    // X14U (Dec 25, BALANCE > Motion): the latest solved pair goes out now instead of with the next 100 ms tick.
    void applyRawrAeNow() {
        std::unique_lock<std::mutex> lock(mutex);
        if (!control.rawrAeActive || fullSizeSequence.failed() || fullSizeSequence.busy() || retainFullSizeFocus ||
            pendingFocus || pendingFocusMode)
            return;
        applyRawrAeLocked();
    }
    void setRawrAeConfigValue(const NativeCameraController::RawrAeConfig& config) {
        std::unique_lock<std::mutex> lock(mutex);
        const bool toggled = rawrAeConfig.enabled != config.enabled;
        rawrAeConfig = config;
        if (!config.enabled) rawrAePending.store(0, std::memory_order_relaxed);
        if (toggled) {
            diag(std::string("CAMERA_RAWR_AE_PREFERENCE enabled=") + (config.enabled ? "true" : "false"));
            // rawr owns S/I on cameras without HAL priority: the UI's modes change.
            applyAePriorityPreferenceLocked();
            const bool priorityMode = control.exposureMode == ExposureControlMode::ShutterPriority ||
                                      control.exposureMode == ExposureControlMode::IsoPriority;
            const bool supported = control.exposureMode == ExposureControlMode::ShutterPriority
                                       ? control.capabilities.shutterPrioritySupported
                                       : control.capabilities.isoPrioritySupported;
            if (priorityMode && !supported) control.exposureMode = ExposureControlMode::Auto;
        }
        applyRawrAeLocked();
        // Sensor-mode keys with an unmeasured ISO coordinate: probe once (cached
        // per camera and key values across launches), as HDR+ Bracketed does.
        if (toggled && config.enabled) restartForSensitivityCalibrationLocked(lock);
    }
    void tickControls(int64_t nowMs) {
        std::unique_lock<std::mutex> lock(mutex);
        // The 50 MP probe never delivers a viewfinder RAW frame: the start ladder would restart it after 4 s.
        if (const auto watched = ladderGeneration.load(std::memory_order_acquire);
            watched != 0 && watched == deviceSession.generation() && !deviceSession.probe50() &&
            noteLadderOutcomeLocked(startLadder.tick(watched, nowMs), "no_first_frame")) {
            lock.unlock();
            if (callbacks.acquisitionFailed) callbacks.acquisitionFailed(watched, 0);
            return;
        }
        if (fullSizeSequence.failed()) return;
        if (fullSizeSequence.expire(nowMs)) {
            invalidateFocusKeepingAfLock(control);
            captureChanged.notify_all();
            longExposureTag.store(0, std::memory_order_relaxed);
            longExposureStartMs.store(-1, std::memory_order_relaxed);
            longExposureSubmitMs.store(-1, std::memory_order_relaxed);
            const auto generation = deviceSession.generation();
            diag("CAMERA_FULL_SIZE_SEQUENCE_TIMEOUT recovery=session_retirement");
            lock.unlock();
            if (callbacks.acquisitionFailed) callbacks.acquisitionFailed(generation, 0);
            return;
        }
        if (fullSizeSequence.busy() || retainFullSizeFocus) return;
        if (pendingFocus || pendingFocusMode) {
            auto pending = std::move(pendingFocus);
            auto mode = std::move(pendingFocusMode);
            pendingFocus = {};
            pendingFocusMode = {};
            lock.unlock();
            if (mode) mode();
            if (pending) pending();
            lock.lock();
            if (fullSizeSequence.busy() || retainFullSizeFocus) return;
        }
        if (cadenceHoldUntilMs != 0 && monotonicMs() >= cadenceHoldUntilMs) releaseCadenceHoldLocked(lock);
        applyRawrAeLocked();
        if (!flashHoldsTapLocked() && focusControls.expireTap(control, nowMs) && deviceSession.request() &&
            deviceSession.session()) {
            diag("CAMERA_CONTROL_REQUEST tapAfCleared reason=explicit_clear");
            submitRepeatingLocked();
        }
        relockLocked(nowMs);
        noteContinuousLocked(nowMs);
        if (noteFocusScanLocked()) return;
        holdLockedFocusLocked();
        startFarCheckLocked();
        singleFocusLocked(nowMs);
        noteLockMovedLocked();
    }
    // X14U (Dec 29): AF-L after a camera restart (a trip to Settings): the new session's lens is anywhere, and a sent
    // distance lands elsewhere, so it focuses once more at the lock's point (the middle for a lock in place).
    void relockLocked(int64_t nowMs) {
        auto& c = control;
        if (!relockPending) return;
        if (c.focusMode != FocusControlMode::LockedAuto || c.tapAfActive || c.afLockHoldDiopters || c.afLockInPlace) {
            relockPending = false;
            return;
        }
        // Not in a 50 MP shot's own session: its focus is carried in.
        if (starting || preparingFocus || shotHandover().carrying() || !deviceSession.request() ||
            !deviceSession.session() || !deviceSession.cameraContext())
            return;
        if (relockSinceMs == 0) relockSinceMs = nowMs;
        if (nowMs - relockSinceMs < kRelockAfterMs) return;  // exposure settles first
        relockPending = false;
        const auto point = lockPoint.value_or(SensorPoint{0.5f, 0.5f});
        const auto plan = focusControls.planTap(c, deviceSession.cameraContext()->geometry, point);
        if (!plan) return;
        focusControls.acceptTap(c, *plan, nowMs);
        diag("CAMERA_FOCUS_RELOCK camera=" + c.capabilities.cameraId + " at=" + std::to_string(point.x) + "," +
             std::to_string(point.y));
        submitRepeatingLocked();
    }
    // X14U far check (Dec 29, FarFocusCheck.h): once for each scan of a tap, a half press or a long press that focused
    // far on the 1x lens, in the photo modes. The green box is there already, and a photo ends it.
    void startFarCheckLocked() {
        auto& c = control;
        // A new session counts its focus epochs from the start again.
        if (farCheckInfinity <= 0 ||
            (farCheckEpoch == c.focusEpoch && farCheckGeneration == deviceSession.generation()) ||
            c.focusTriggerTimestampNs == 0 ||
            c.focusObservedEpoch != c.focusEpoch || c.focusTimestampNs <= c.focusTriggerTimestampNs || !c.afState ||
            *c.afState != ACAMERA_CONTROL_AF_STATE_FOCUSED_LOCKED || !c.appliedFocusDistance ||
            !(c.tapAfActive || c.focusMode == FocusControlMode::LockedAuto) ||
            c.focusMode == FocusControlMode::Manual || (c.capabilities.cameraId == "0" && !c.afLockHoldDiopters))
            return;
        farCheckEpoch = c.focusEpoch;
        farCheckGeneration = deviceSession.generation();
        const float af = c.afLockHoldDiopters.value_or(*c.appliedFocusDistance);
        const auto& region = focusControls.afRegion();
        if (!faceOptions().farCheck.load(std::memory_order_relaxed) || !FarFocusCheck::applies(af, farCheckInfinity) ||
            !region || cadencePolicy.videoMode() || c.recordingFps > 0 || preparingFocus || focusSweepOn ||
            shotHandover().carrying() || !c.capabilities.manualFocusSupported || !deviceSession.cameraContext())
            return;
        const auto& g = deviceSession.cameraContext()->geometry;
        const auto& a = g.activeArray;
        const double w = a.right - a.left, h = a.bottom - a.top;
        if (w <= 0 || h <= 0 || g.rawBufferWidth < 400 || g.rawBufferHeight < 400) return;
        const double sx = g.rawBufferWidth / w, sy = g.rawBufferHeight / h;
        farFocusFeed().open(farFocusRect(((*region)[0] - a.left) * sx, ((*region)[1] - a.top) * sy,
                                         ((*region)[2] - a.left) * sx, ((*region)[3] - a.top) * sy, g.rawBufferWidth,
                                         g.rawBufferHeight));
        farCheckStartNs = c.focusTimestampNs;
        farCheck.start(af, farCheckInfinity, c.focusTimestampNs);
    }
    void farCheckFrameLocked(uint64_t timestampNs) {
        if (!farCheck.running()) return;
        auto& c = control;
        // A new tap, AF back, another session or a full-size shot: the lens is theirs.
        if (farCheckEpoch != c.focusEpoch || farCheckGeneration != deviceSession.generation() ||
            fullSizeSequence.busy() || c.focusMode == FocusControlMode::Manual) {
            farCheck.stop();
            farFocusFeed().close();
            diag("CAMERA_FAR_CHECK dropped=1");
            return;
        }
        const bool still = farFocusFeed().stillStarting();
        auto action = FarFocusCheck::Action::None;
        for (const auto& reading : farFocusFeed().take()) {
            action = farCheck.onReading(reading);
            if (action != FarFocusCheck::Action::None) break;
        }
        // A photo doesn't start a move either.
        if (still && action == FarFocusCheck::Action::GoToInfinity) action = farCheck.finish();
        if (action == FarFocusCheck::Action::None && (still || farCheck.timedOut(timestampNs))) action = farCheck.finish();
        if (action == FarFocusCheck::Action::None) return;
        const auto hold = [&](float diopters) {
            c.afLockHoldDiopters = diopters;
            c.afState = ACAMERA_CONTROL_AF_STATE_FOCUSED_LOCKED;
            submitRepeatingLocked();
        };
        if (action == FarFocusCheck::Action::GoToInfinity) {
            hold(farCheck.infinity());
            return;
        }
        farFocusFeed().close();
        if (action == FarFocusCheck::Action::KeepAutofocus) hold(farCheck.autofocus());
        diag("CAMERA_FAR_CHECK camera=" + c.capabilities.cameraId + " autofocus=" + std::to_string(farCheck.autofocus()) +
             " infinity=" + std::to_string(farCheck.infinity()) + " kept=" +
             (action == FarFocusCheck::Action::KeepInfinity ? "infinity" : "autofocus") +
             " moved=" + (farCheck.moved() ? "1" : "0") + " detailAutofocus=" + std::to_string(farCheck.detailAtAutofocus() * 1e6) +
             " detailInfinity=" + std::to_string(farCheck.detailAtInfinity() * 1e6) + " still=" + (still ? "1" : "0") +
             " ms=" + std::to_string((int64_t(timestampNs) - int64_t(farCheckStartNs)) / 1'000'000));
    }
    // X14U (user, Dec 29: "AF reading was stuck at some occasions and really slow to adapt on other"): what continuous
    // AF does, for the log: each change of state or place, at most about three a second.
    void noteContinuousLocked(int64_t nowMs) {
        const auto& c = control;
        if (c.focusMode != FocusControlMode::Continuous || c.tapAfActive || c.focusRests || c.afLockHoldDiopters ||
            c.viewfinderFocusHold || !c.afState || !c.appliedFocusDistance || nowMs - continuousNotedMs < 300)
            return;
        const int state = int(*c.afState);
        if (state == continuousState && std::fabs(*c.appliedFocusDistance - continuousDiopters) < 0.03f) return;
        diag("CAMERA_FOCUS_CONTINUOUS camera=" + c.capabilities.cameraId + " state=" + std::to_string(state) +
             " diopters=" + std::to_string(*c.appliedFocusDistance) + " lensState=" +
             std::to_string(c.lensState ? int(*c.lensState) : -1) + " sinceMs=" +
             std::to_string(continuousNotedMs > 0 ? nowMs - continuousNotedMs : 0));
        continuousState = state;
        continuousDiopters = *c.appliedFocusDistance;
        continuousNotedMs = nowMs;
    }
    // Not expected: the driver moved a lens that AF-L left to the camera's own lock.
    void noteLockMovedLocked() {
        const auto& c = control;
        const bool lockedNow = c.focusMode == FocusControlMode::LockedAuto && !c.afLockHoldDiopters &&
                               c.appliedFocusDistance && c.afState &&
                               (*c.afState == ACAMERA_CONTROL_AF_STATE_FOCUSED_LOCKED ||
                                *c.afState == ACAMERA_CONTROL_AF_STATE_NOT_FOCUSED_LOCKED);
        if (!lockedNow) {
            lockDistance.reset();
        } else if (!lockDistance) {
            lockDistance = *c.appliedFocusDistance;
            lockMoveNoted = false;
        } else if (!lockMoveNoted && !focusDistanceMatches(*c.appliedFocusDistance, *lockDistance)) {
            lockMoveNoted = true;
            diag("CAMERA_FOCUS_LOCK_MOVED camera=" + c.capabilities.cameraId + " from=" + std::to_string(*lockDistance) +
                 " to=" + std::to_string(*c.appliedFocusDistance));
        }
    }
    // X14U (Dec 28, user: "in my olympus i have continue focus off. can we offer a toggle for this?"): Continuous AF off.
    // Follows the setting and the mode (Video keeps continuous AF), and once continuous AF has focused after a start, a
    // lens change or leaving MF, leaves the lens there. Camera 0 is held by its distance: its driver refocuses a lens
    // left alone in AF_MODE_AUTO after 3-4 s; on the others the reported distance can be off (5x, Dec 16).
    void singleFocusLocked(int64_t nowMs) {
        auto& c = control;
        const bool ready = deviceSession.request() && deviceSession.session();
        if (!ready || starting || preparingFocus) return;
        const bool single = !faceOptions().continuousAf.load(std::memory_order_relaxed) &&
                            !cadencePolicy.videoMode() && c.recordingFps <= 0;
        if (single != c.singleAf) {
            c.singleAf = single;
            singleWaitSinceMs = 0;
            diag(std::string("CAMERA_FOCUS_SINGLE on=") + (single ? "1" : "0"));
            if (!single && c.focusRests) {
                focusControls.leaveRest(c);
                submitRepeatingLocked();
            }
        }
        if (!single || c.focusMode != FocusControlMode::Continuous || c.tapAfActive || !c.capabilities.tapAfSupported) {
            singleWaitSinceMs = 0;
            restingAt.reset();
            return;
        }
        if (!c.focusRests) {
            restingAt.reset();  // a new session: the last one's distance isn't this lens's
            if (c.viewfinderFocusHold || c.focusObservedEpoch != c.focusEpoch || c.focusObservedAtMs <= 0 || !c.afState)
                return;
            if (singleWaitSinceMs == 0) singleWaitSinceMs = nowMs;
            // Focused, or it gave up (a dark scene) for two seconds.
            const bool gaveUp = *c.afState == ACAMERA_CONTROL_AF_STATE_PASSIVE_UNFOCUSED &&
                                nowMs - singleWaitSinceMs >= 2000;
            if (*c.afState != ACAMERA_CONTROL_AF_STATE_PASSIVE_FOCUSED && !gaveUp) return;
            focusControls.rest(c);
            if (c.capabilities.cameraId == "0" && c.capabilities.manualFocusSupported &&
                c.capabilities.focusDistanceReadoutTrustworthy && c.appliedFocusDistance &&
                std::isfinite(*c.appliedFocusDistance)) {
                c.afLockHoldDiopters = c.appliedFocusDistance;
                c.afState = ACAMERA_CONTROL_AF_STATE_FOCUSED_LOCKED;
            }
            submitRepeatingLocked();
        }
        singleWaitSinceMs = 0;
        // A half press let go early: its scan still ends by itself.
        if (!c.appliedFocusDistance || (c.afState && *c.afState == ACAMERA_CONTROL_AF_STATE_ACTIVE_SCAN)) return;
        if (!restingAt) {
            restingAt = *c.appliedFocusDistance;
            restMoveNoted = false;
            diag("CAMERA_FOCUS_REST camera=" + c.capabilities.cameraId + " diopters=" + std::to_string(*restingAt) +
                 " held=" + (c.afLockHoldDiopters ? "1" : "0"));
        } else if (!restMoveNoted && !focusDistanceMatches(*c.appliedFocusDistance, *restingAt)) {
            // Not expected: the driver moved a lens that nothing asked to move.
            restMoveNoted = true;
            diag("CAMERA_FOCUS_REST_MOVED camera=" + c.capabilities.cameraId + " from=" + std::to_string(*restingAt) +
                 " to=" + std::to_string(*c.appliedFocusDistance));
        }
    }
    // X14U (Dec 28, user: distant low-contrast scenes at dusk on the 3.2x): how a tap's or AF-L's scan ended goes to the
    // log, once a scan; a failed one is tried once more over a third of the picture around the same point (the tap's
    // own area is a tenth). True: the second scan has just been asked for, so nothing is held yet.
    bool noteFocusScanLocked() {
        auto& c = control;
        if (!(c.tapAfActive || c.focusRests) || c.afLockHoldDiopters || focusScanNoted == c.focusEpoch) return false;
        if (c.focusObservedEpoch != c.focusEpoch || c.focusTriggerTimestampNs == 0 ||
            c.focusTimestampNs <= c.focusTriggerTimestampNs) return false;
        const bool focused = c.afState && *c.afState == ACAMERA_CONTROL_AF_STATE_FOCUSED_LOCKED;
        if (!focused && !(c.afState && *c.afState == ACAMERA_CONTROL_AF_STATE_NOT_FOCUSED_LOCKED)) return false;
        focusScanNoted = c.focusEpoch;
        const bool ready = deviceSession.request() && deviceSession.session() && deviceSession.cameraContext();
        const bool again = !focused && ready && !preparingFocus && focusControls.mayWiden(c) &&
                           propInt("debug.rawr.af_second_try", 1) != 0;
        diag("CAMERA_FOCUS_SCAN camera=" + c.capabilities.cameraId + " focused=" + (focused ? "1" : "0") +
             " diopters=" + std::to_string(c.appliedFocusDistance.value_or(-1.0f)) +
             " ms=" + std::to_string((c.focusTimestampNs - c.focusTriggerTimestampNs) / 1'000'000) +
             " area=" + (focusControls.widened() ? "third" : "tenth") + " again=" + (again ? "1" : "0"));
        if (!again) return false;
        // As a new tap: the CANCEL goes out before the new START.
        focusControls.cancelTrigger();
        submitRepeatingLocked();
        if (!focusControls.widen(c, deviceSession.cameraContext()->geometry)) return false;
        submitRepeatingLocked();
        return true;
    }
    // X14U (Nov 29): AF-L, once its scan has ended (focused or not), holds the lens at the distance it reported, with
    // AF off: on camera 0 routes the driver refocused an AUTO lock after ~3-4 s. Only where the distance readout is
    // calibrated (otherwise the lens would move); elsewhere AF-L stays the plain AUTO lock.
    void holdFocusHere() {
        std::lock_guard<std::mutex> lock(mutex);
        if (fullSizeSequence.busy() || retainFullSizeFocus) {
            pendingFocus = [this] { holdFocusHere(); };
            return;
        }
        auto& c = control;
        if (c.focusMode != FocusControlMode::LockedAuto) return;
        // Dec 29 (user's test: far shore, 3.2x and 5x, a half press after a tap): sent the distance it had just reported,
        // the lens went nearer (half the fine detail, the twigs in front sharp); left alone it stayed sharp. So the
        // lock is the scan's own, or on camera 0 the distance already held. With no scan (the A button) the lens is
        // left where continuous AF had it.
        const bool scanned = c.afLockHoldDiopters ||
                             (c.focusTriggerTimestampNs != 0 && c.afState &&
                              (*c.afState == ACAMERA_CONTROL_AF_STATE_FOCUSED_LOCKED ||
                               *c.afState == ACAMERA_CONTROL_AF_STATE_NOT_FOCUSED_LOCKED));
        // Locked while a tap's scan still runs: it ends in the lock by itself.
        const bool scanning = !scanned && c.tapAfActive && (!c.afState || c.focusTriggerTimestampNs != 0);
        if (c.capabilities.cameraId != "0" || c.afLockHoldDiopters || scanning) {
            if (!scanned && !scanning) {
                lockPoint.reset();
                c.afLockInPlace = true;
                c.afState = ACAMERA_CONTROL_AF_STATE_FOCUSED_LOCKED;
            }
            diag("CAMERA_CONTROL_REQUEST afLockKept diopters=" + std::to_string(c.appliedFocusDistance.value_or(-1.0f)) +
                 " scan=" + (scanned ? "done" : scanning ? "running" : "none"));
            if (deviceSession.request() && deviceSession.session()) submitRepeatingLocked();
            return;
        }
        // Without a calibrated readout: the plain AUTO lock with no trigger (the lens stays unless the driver moves it).
        if (!c.capabilities.manualFocusSupported || !c.capabilities.focusDistanceReadoutTrustworthy ||
            !c.appliedFocusDistance || !std::isfinite(*c.appliedFocusDistance)) return;
        c.afLockHoldDiopters = *c.appliedFocusDistance;
        c.afState = ACAMERA_CONTROL_AF_STATE_FOCUSED_LOCKED;
        diag("CAMERA_CONTROL_REQUEST afLockHold diopters=" + std::to_string(*c.afLockHoldDiopters) + " inPlace=1");
        if (deviceSession.request() && deviceSession.session()) submitRepeatingLocked();
    }
    // X14U (Dec 2): a continuous-AF tap is held the same way once its scan ends, until the tap's hold time runs out
    // (expireTap -> clearTap -> invalidateFocus drops the hold) or the next tap: camera 0 routes (DCG, apertures other
    // than f/2, 0.5x) refocused a tap after ~3-4 s whatever "Tap focus holds for" said.
    void holdLockedFocusLocked() {
        auto& c = control;
        // Dec 16 (user): camera 0 only, the camera that refocused. On the 5x (camera 5) the distance reported at
        // the lock was off (held 1.70 D after continuous AF was sharp at ~0.43 m), so the hold blurred the tap.
        const bool tapHold = (c.tapAfActive || c.focusRests) && c.focusMode == FocusControlMode::Continuous &&
                             !c.capabilities.tapAfHoldsUntilNextTap && c.capabilities.cameraId == "0";
        if ((c.focusMode != FocusControlMode::LockedAuto && !tapHold) || c.afLockHoldDiopters) return;
        if (c.capabilities.cameraId != "0") return;  // Dec 29: see holdFocusHere
        if (!c.capabilities.manualFocusSupported || !c.capabilities.focusDistanceReadoutTrustworthy) return;
        if (c.focusObservedEpoch != c.focusEpoch || c.focusTriggerTimestampNs == 0 ||
            c.focusTimestampNs <= c.focusTriggerTimestampNs) return;
        if (!c.afState || (*c.afState != ACAMERA_CONTROL_AF_STATE_FOCUSED_LOCKED &&
                           *c.afState != ACAMERA_CONTROL_AF_STATE_NOT_FOCUSED_LOCKED)) return;
        if (!c.appliedFocusDistance || !std::isfinite(*c.appliedFocusDistance)) return;
        if (!deviceSession.request() || !deviceSession.session()) return;
        c.afLockHoldDiopters = *c.appliedFocusDistance;
        diag(std::string("CAMERA_CONTROL_REQUEST ") + (tapHold ? "tapAfHold" : "afLockHold") +
             " diopters=" + std::to_string(*c.afLockHoldDiopters));
        submitRepeatingLocked();
    }
    void focusAt(float nx, float ny, uint64_t requestId) {
        std::lock_guard<std::mutex> lock(mutex);
        if (fullSizeSequence.busy() || retainFullSizeFocus) {
            pendingFocus = [this, nx, ny, requestId] { focusAt(nx, ny, requestId); };
            return;
        }
        control.focusRequestId = std::max(control.focusRequestId, requestId);
        if (!std::isfinite(nx) || !std::isfinite(ny) || !deviceSession.request() || !deviceSession.cameraContext() ||
            !control.capabilities.tapAfSupported) {
            diag(std::string("CAMERA_CONTROL_REQUEST tapAfIgnored hasRequest=") +
                 (deviceSession.request() ? "true" : "false") +
                 " hasContext=" + (deviceSession.cameraContext() ? "true" : "false") +
                 " supported=" + (control.capabilities.tapAfSupported ? "true" : "false"));
            return;
        }
        const auto plan = focusControls.planTap(control, deviceSession.cameraContext()->geometry, {nx, ny});
        if (!plan) {
            diag("CAMERA_CONTROL_REQUEST tapAfIgnored reason=bad_crop");
            return;
        }
        // Keep the two submissions ordered: CANCEL the existing trigger first,
        // then install the new region/START using the same controller lock.
        // A START from a locked AF state begins a new scan anyway; on vivo-gated
        // routes the CANCEL itself crashes the provider in a dim scene.
        if (plan->cancelFirst && !control.capabilities.tapAfHoldsUntilNextTap) {
            focusControls.cancelTrigger();
            submitRepeatingLocked();
        }
        focusControls.acceptTap(
            control, *plan,
            std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now().time_since_epoch())
                .count());
        lockPoint = SensorPoint{nx, ny};
        relockPending = false;
        std::ostringstream d;
        d << "CAMERA_CONTROL_REQUEST tapAfSensor=" << std::clamp(nx, 0.0f, 1.0f) << ',' << std::clamp(ny, 0.0f, 1.0f)
          << " region=" << plan->region[0] << ',' << plan->region[1] << ',' << plan->region[2] << ','
          << plan->region[3];
        diag(d.str());
        submitRepeatingLocked();
    }
};

NativeCameraController::NativeCameraController(PreviewCallbacks callbacks)
    : impl_(std::make_unique<Impl>(std::move(callbacks))) {
    impl_->deviceSession.setCompanionSink(impl_->callbacks.companionFrame, impl_->callbacks.companionReleased);
}
NativeCameraController::~NativeCameraController() = default;
void NativeCameraController::setActive(bool active) { impl_->setActive(active); }
bool NativeCameraController::setLensId(const std::string& lensId) { return impl_->setLens(lensId); }
const CameraProfile& deviceBuiltInCameraProfile() { return builtInCameraProfile(activeProfileId(deviceProfileMatch())); }

bool NativeCameraController::setProfile(CameraProfile profile) { return impl_->setProfile(std::move(profile)); }
void NativeCameraController::rejectProfile(const std::string& error) { impl_->rejectProfile(error); }
void NativeCameraController::setExperimentalZeroCopyEnabled(bool enabled) {
    std::lock_guard<std::mutex> lock(impl_->mutex);
    impl_->experimentalZeroCopyEnabled = enabled;
}
void NativeCameraController::framePaired(uint64_t generation) {
    if (uint64_t watched = generation;
        generation != 0 && impl_->ladderGeneration.compare_exchange_strong(watched, 0, std::memory_order_acq_rel)) {
        std::lock_guard<std::mutex> lock(impl_->mutex);
        impl_->startLadder.firstFrame(generation);
    }
    uint64_t expected = generation;
    if (generation == 0 || impl_->companionDetachGeneration.load(std::memory_order_acquire) != generation ||
        !impl_->companionDetachGeneration.compare_exchange_strong(expected, 0, std::memory_order_acq_rel))
        return;
    std::lock_guard<std::mutex> lock(impl_->mutex);
    if (!impl_->active || generation != impl_->deviceSession.generation()) return;
    if (impl_->deviceSession.detachCompanionTarget([this](const std::string& line) { impl_->diag(line); }))
        impl_->submitRepeatingLocked();
}
void NativeCameraController::setPreferredCameraId(const std::string& id) {
    std::lock_guard<std::mutex> lock(impl_->mutex);
    impl_->preferredCameraId = id;
}
void NativeCameraController::setAccessRoute(const std::string& route) {
    std::lock_guard<std::mutex> lock(impl_->mutex);
    impl_->accessRoute = route.empty() ? "direct" : route;
}
CameraControlState NativeCameraController::controlState() const { return impl_->getControlState(); }
std::optional<double> NativeCameraController::longFrameRoomEv() const { return impl_->longFrameRoomEv(); }
std::optional<NativeCameraController::LongExposure> NativeCameraController::deferredCaptureExposure() const {
    return impl_->deferredCaptureExposure();
}
bool NativeCameraController::captureFullSize(uint64_t requestId, uint32_t count, bool retainFocus, bool moreExposures) {
    return impl_->captureFullSize(requestId, count, retainFocus, moreExposures);
}
bool NativeCameraController::waitFullSizeIdle(int64_t timeoutMs) { return impl_->waitFullSizeIdle(timeoutMs); }
void NativeCameraController::releaseFullSizeFocus() {
    std::lock_guard<std::mutex> lock(impl_->mutex);
    // Releasing a software snapshot never changes AF mode or triggers a scan.
    impl_->fullSizeFocusDistance.reset();
    impl_->retainFullSizeFocus = false;
    impl_->fullSizeMoreExposures = false;
}
bool NativeCameraController::hasFullSizeCapture() const { return impl_->hasFullSizeCapture(); }
uint32_t NativeCameraController::fullSizeBurstLimit() const {
    std::lock_guard<std::mutex> lock(impl_->mutex);
    return impl_->fullSizeBurstLimit;
}
bool NativeCameraController::fullSizeBurstSequential() const {
    std::lock_guard<std::mutex> lock(impl_->mutex);
    return impl_->fullSizeBurstSequential;
}
bool NativeCameraController::captureLongExposure(uint64_t requestId, LongExposure* submitted, uint32_t count) {
    return impl_->captureLongExposure(requestId, submitted, count);
}
bool NativeCameraController::abortLongExposure() { return impl_->abortLongExposure(); }
void NativeCameraController::setStillExposureOverride(int64_t exposureTimeNs, int32_t sensitivity) {
    impl_->setStillExposureOverride(exposureTimeNs, sensitivity);
}
void NativeCameraController::setBracketViewfinder(int64_t meterExposureNs, int32_t meterSensitivity) {
    impl_->setBracketViewfinder(meterExposureNs, meterSensitivity);
}
std::optional<NativeCameraController::LongExposure> NativeCameraController::takeStillExposureOverride() {
    return impl_->takeStillExposureOverride();
}
bool NativeCameraController::captureBracketStill(uint64_t requestId, LongExposure exposure) {
    return impl_->captureBracketStill(requestId, exposure);
}
bool NativeCameraController::beginBracketBurst(int64_t setExposureNs) { return impl_->beginBracketBurst(setExposureNs); }
int64_t NativeCameraController::bracketBurstWaitMs() const { return impl_->bracketBurstWaitMs(); }
int NativeCameraController::submitBracketBurst(std::vector<uint64_t>& failed) { return impl_->submitBracketBurst(failed); }
void NativeCameraController::setFlashMode(int mode) { impl_->setFlashMode(mode); }
bool NativeCameraController::flashStillArmed() const { return impl_->flashStillArmed(); }
bool NativeCameraController::captureFlash(uint64_t requestId) { return impl_->captureFlash(requestId); }
bool NativeCameraController::captureRextureLongFrames(uint64_t requestId, const metadata::FrameMetadataSnapshot& base, uint32_t count) {
    return impl_->captureRextureLongFrames(requestId, base, count);
}
int NativeCameraController::videoRotationDegrees(int deviceRotationDegrees) const {
    std::lock_guard<std::mutex> lock(impl_->mutex);
    if (!impl_->deviceSession.cameraContext() || impl_->deviceSession.cameraContext()->lensFacing < 0) return -1;
    return geometry::videoRotationDegrees(
        impl_->deviceSession.cameraContext()->geometry.sensorOrientationDegrees, deviceRotationDegrees,
        impl_->deviceSession.cameraContext()->lensFacing == ACAMERA_LENS_FACING_FRONT);
}
bool NativeCameraController::setExposureMode(ExposureControlMode mode) { return impl_->setExposureModeValue(mode); }
void NativeCameraController::setManualExposureTimeNs(int64_t value) { impl_->setManualExposure(value); }
void NativeCameraController::setManualSensitivity(int32_t value) { impl_->setManualIso(value); }
void NativeCameraController::setSensitivityCalibrationStore(const std::string& path) {
    std::lock_guard<std::mutex> lock(impl_->mutex);
    impl_->sensitivityStorePath = path;
    impl_->loadSensitivityStoreLocked();
}
void NativeCameraController::setExposureCompensationSteps(int32_t value) { impl_->setEvSteps(value); }
void NativeCameraController::setRawrAeConfig(const RawrAeConfig& config) { impl_->setRawrAeConfigValue(config); }
void NativeCameraController::setExposureHeld(bool held) {
    if (impl_->exposureHeld.exchange(held, std::memory_order_relaxed) == held) return;
    std::lock_guard<std::mutex> lock(impl_->mutex);
    impl_->control.exposureHeld = held;
    impl_->diag(std::string("CAMERA_EXPOSURE_HELD held=") + (held ? "true" : "false") +
                " rawrAe=" + (impl_->control.rawrAeActive ? "1" : "0"));
    // Rawr AE's pair is on the request already; the camera's own AE needs its lock sent.
    if (!impl_->control.rawrAeActive && impl_->control.exposureMode != ExposureControlMode::Manual &&
        !impl_->fullSizeSequence.busy() && impl_->deviceSession.request() && impl_->deviceSession.session())
        impl_->submitRepeatingLocked();
}
bool NativeCameraController::exposureHeld() const noexcept {
    return impl_->exposureHeld.load(std::memory_order_relaxed);
}
NativeCameraController::RawrAeContext NativeCameraController::rawrAeContext() const {
    std::lock_guard<std::mutex> lock(impl_->rawrAeContextMutex);
    return impl_->rawrAePublished;
}
void NativeCameraController::observePreviewBlackFloor(const metadata::FrameMetadataSnapshot& frame,
                                                       const std::optional<std::array<float, 4>>& floor) {
    if (!frame.cameraContext || !frame.cameraContext->guardStillExposure || frame.optimizedStillRequestId) return;
    const bool manualResult = frame.aeMode == 0 && frame.requestedSensitivity && frame.requestedExposureTimeNs;
    const auto four = [](const std::array<float, 4>& v) {
        char text[64];
        std::snprintf(text, sizeof(text), "%.0f,%.0f,%.0f,%.0f", v[0], v[1], v[2], v[3]);
        return std::string(text);
    };
    char white[24];
    std::snprintf(white, sizeof(white), "%.0f", frame.effectiveWhiteLevel);
    impl_->stillExposureGuard.observe(frame.cameraContext->cameraContextGeneration,
        {manualResult ? *frame.requestedExposureTimeNs : frame.exposureTimeNs,
         manualResult ? *frame.requestedSensitivity : frame.sensitivity, !manualResult, frame.timestampNs},
        Impl::monotonicMs(), blackFloorAgrees(floor, frame.blackLevelPhysicalRggb, frame.effectiveWhiteLevel),
        "floor=" + (floor ? four(*floor) : std::string("none")) + " black=" + four(frame.blackLevelPhysicalRggb) +
            " white=" + white);
}
bool NativeCameraController::dcgActive() const {
    std::lock_guard<std::mutex> lock(impl_->mutex);
    const auto route = impl_->selectedRouteLocked();
    if (!route) return false;
    for (const auto& key : route->vendorKeys)
        if (key.enabled && key.tag.size() >= 29 && key.tag.compare(key.tag.size() - 29, 29, "sensor_meta_data.current_mode") == 0 && key.values.size() == 1 &&
            key.values[0] == 7.0)
            return true;
    return false;
}

void NativeCameraController::setRawrAeSettled(bool settled) noexcept {
    impl_->rawrAeSettled.store(settled, std::memory_order_relaxed);
}
bool NativeCameraController::exposureSettled() const {
    if (rawrAeContext().engaged) return impl_->rawrAeSettled.load(std::memory_order_relaxed);
    const int32_t state = impl_->lastAeState.load(std::memory_order_relaxed);
    return state == -1 || state == ACAMERA_CONTROL_AE_STATE_CONVERGED || state == ACAMERA_CONTROL_AE_STATE_LOCKED ||
           state == ACAMERA_CONTROL_AE_STATE_FLASH_REQUIRED;
}
void NativeCameraController::setRawrAeRequest(int64_t exposureTimeNs, int32_t sensitivity, float digitalGainEv,
                                              float shownEv) {
    if (exposureTimeNs <= 0 || exposureTimeNs >= (int64_t(1) << 40) || sensitivity <= 0 || sensitivity > 0xFFFFFF)
        return;
    impl_->rawrAeDigitalGainEv.store(std::isfinite(digitalGainEv) ? std::max(0.0f, digitalGainEv) : 0.0f,
                                     std::memory_order_relaxed);
    impl_->rawrAeShownEv.store(std::isfinite(shownEv) ? shownEv : 0.0f, std::memory_order_relaxed);
    impl_->rawrAeRequestIso.store(sensitivity, std::memory_order_relaxed);
    impl_->rawrAePending.store(uint64_t(exposureTimeNs) << 24 | uint64_t(sensitivity), std::memory_order_relaxed);
}
bool NativeCameraController::setWhiteBalanceMode(WhiteBalanceControlMode mode, int64_t requestId) {
    return impl_->setWhiteBalanceModeValue(mode, requestId);
}
void NativeCameraController::setWhiteBalanceTempTint(int32_t temperatureK, int32_t tint, int32_t editedAxes,
                                                     int64_t requestId) {
    impl_->setWhiteBalanceTempTint(temperatureK, tint, editedAxes, requestId);
}
void NativeCameraController::setWhiteBalanceLocked(int32_t temperatureK, int32_t tint, int64_t requestId) {
    impl_->setWhiteBalanceLockedValue(temperatureK, tint, requestId);
}
void NativeCameraController::setOisEnabled(bool enabled) { impl_->setOisEnabledValue(enabled); }
void NativeCameraController::setAntibandingMode(uint8_t mode) { impl_->setAntibandingModeValue(mode); }
void NativeCameraController::setAutoMinFps(int fps) { impl_->setAutoMinFpsValue(fps); }
void NativeCameraController::setAePriorityDisabled(bool disabled) { impl_->setAePriorityDisabledValue(disabled); }
void NativeCameraController::setFaceDetectionEnabled(bool enabled) { impl_->setFaceDetectionEnabledValue(enabled); }
void NativeCameraController::setVideoMode(bool video, int fps) { impl_->setVideoModeValue(video, fps); }
void NativeCameraController::setShutterAngleDegrees(double degrees) { impl_->setShutterAngle(degrees); }
void NativeCameraController::applyRawrAeNow() { impl_->applyRawrAeNow(); }
void NativeCameraController::tickControls(int64_t nowMs) { impl_->tickControls(nowMs); }
bool NativeCameraController::setRecordingFps(int fps) {
    // Camera route/DCG setup can expose control capabilities before the first
    // repeating request is accepted. Retry a bounded number of times without
    // holding the camera mutex; unsupported FPS still returns false.
    for (int attempt = 0; attempt < (fps > 0 ? 8 : 1); ++attempt) {
        if (impl_->setRecordingFpsValue(fps)) return true;
        if (fps > 0 && attempt < 7) std::this_thread::sleep_for(std::chrono::milliseconds(150));
    }
    return false;
}
void NativeCameraController::setSpotMeteringTargetSensorNormalized(bool active, float x, float y) {
    impl_->setSpotMeteringTarget(x, y, active);
}
void NativeCameraController::holdFocusHere() { impl_->holdFocusHere(); }
bool NativeCameraController::setFocusMode(FocusControlMode mode, uint64_t requestId) {
    return impl_->setFocusModeValue(mode, requestId);
}
void NativeCameraController::focusAtSensorNormalized(float x, float y, uint64_t requestId) {
    impl_->focusAt(x, y, requestId);
}
void NativeCameraController::acknowledgeFocusRequest(uint64_t requestId) {
    std::lock_guard<std::mutex> lock(impl_->mutex);
    impl_->control.focusRequestId = std::max(impl_->control.focusRequestId, requestId);
}
void NativeCameraController::clearTapAf(uint64_t requestId) { impl_->clearTapAf(requestId); }
void NativeCameraController::setFocusSweep(bool on, std::optional<float> diopters) { impl_->setFocusSweep(on, diopters); }
void NativeCameraController::setManualFocusNormalized(float value, uint64_t requestId) {
    impl_->setManualFocus(value, requestId);
}
bool NativeCameraController::stillCaptureMetadataReady() { return impl_->stillMetadataReady(); }
void NativeCameraController::shutdown() { impl_->shutdown(); }

}  // namespace rawrcam::camera
