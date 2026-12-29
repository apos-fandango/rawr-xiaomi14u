// Adapts narrow frame ports to session-owned domain collaborators.

#include <android/log.h>
#include <sys/system_properties.h>

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <ctime>
#include <utility>

#include "camera/FarFocusCheck.h"
#include "capture/multiframe/MergeExposure.h"
#include "color/AePostGainCurve.h"
#include "camera/NativeCameraController.h"
#include "camera/SensitivityScale.h"
#include "color/AutoKeyExposure.h"
#include "image_scopes/types.h"
#include "pipeline/ViewfinderFrameCounter.h"
#include "session/SessionEngine.h"
#include "tonemap/TonemapMath.h"

namespace rawrcam::session {

SessionFrameCallbacks::SessionFrameCallbacks(SessionEngine* engine) : engine_(engine) {}

void SessionFrameCallbacks::postDiagnostic(const std::string& line) { engine_->appendDiagnostic(line); }

std::string SessionFrameCallbacks::nightProbe() const {
    NightProbe p;
    {
        std::lock_guard<std::mutex> lock(probeMutex_);
        p = probe_;
    }
    if (!p.valid) return "{\"valid\":false}";
    timespec now{};
    clock_gettime(CLOCK_BOOTTIME, &now);
    const double nowNs = double(now.tv_sec) * 1e9 + double(now.tv_nsec);
    const double ageMs = std::max(0.0, (nowNs - double(p.timestampNs)) / 1e6);
    char buf[256];
    std::snprintf(buf, sizeof buf,
                  "{\"valid\":true,\"ageMs\":%.0f,\"shutterNs\":%.0f,\"iso\":%.1f,\"keyEv\":%.4f,\"p90Ev\":%.4f,"
                  "\"clipEv\":%.4f}",
                  ageMs, p.shutterNs, p.iso, double(p.keyEv), double(p.p90Ev), double(p.clipEv));
    return buf;
}
void SessionFrameCallbacks::observePreviewBlackFloor(const metadata::FrameMetadataSnapshot& frame,
                                                       const std::optional<std::array<float, 4>>& floor) {
    if (auto* controller = engine_->cameraControls_.controller()) controller->observePreviewBlackFloor(frame, floor);
}
void SessionFrameCallbacks::postAudit(const std::string& line) { engine_->recordPipelineAuditLine(line); }
void SessionFrameCallbacks::notifySwapchainOutOfDate() {
    {
        engine_->recreateSwapchainAfterOutOfDate();
    }
}
void SessionFrameCallbacks::finalizeDetachedStill() {
    {
        engine_->finalizeDeferredSurfaceDetach();
    }
}

namespace {
// Realized exposure (shutter ns x request-coordinate ISO) of a delivered frame.
// AE OFF frames carry the exact request, unless the camera reports it ran another ISO;
// Camera2 AE frames convert the reported ISO through the learned coordinate ratio.
struct RawrFrameExposure {
    double shutterNs = 0.0, iso = 0.0;
    [[nodiscard]] double logExposure() const { return std::log2(shutterNs * iso); }
};
std::optional<RawrFrameExposure> rawrFrameExposure(const rawrcam::metadata::FrameMetadataSnapshot& m,
                                                   double reportedPerRequest) {
    constexpr int32_t kAeModeOff = 0;
    RawrFrameExposure e;
    e.shutterNs = double(m.exposureTimeNs > 0 ? m.exposureTimeNs : m.requestedExposureTimeNs.value_or(0));
    if (m.aeMode == kAeModeOff && m.requestedSensitivity && *m.requestedSensitivity > 0) {
        e.iso = rawrcam::camera::realizedRequestIso(double(*m.requestedSensitivity), double(m.sensitivity), reportedPerRequest);
    } else if (m.sensitivity > 0)
        e.iso = double(m.sensitivity) / (reportedPerRequest > 0.0 ? reportedPerRequest : 1.0);
    if (!(e.shutterNs > 0.0) || !(e.iso > 0.0)) return std::nullopt;
    return e;
}
}  // namespace

// Share of the Matrix key the focus area takes, in EV. Tuning:
// `adb shell setprop debug.rawr.ae_focus_share 0..100` (percent; read once
// per process).
// Dec 16: highlight headroom cap (rawr AE runs the sensor up to this far under the shown exposure when highlights
// need it; the post gain carries it back). adb debug.rawr.ae_headroom_ev, read live so 1 / 2 / 3 can be compared on
// one scene: the DCG test (its shadows are clean enough that more headroom may cost little). Default 1 EV (upstream).
static float rawrAeHeadroomCapEv() {
    char value[PROP_VALUE_MAX]{};
    if (__system_property_get("debug.rawr.ae_headroom_ev", value) > 0) {
        const float v = float(std::atof(value));
        if (std::isfinite(v)) return std::clamp(v, 0.0f, 3.0f);
    }
    return 1.0f;
}

static float rawrAeFocusShare() {
    static const float share = [] {
        char value[PROP_VALUE_MAX]{};
        if (__system_property_get("debug.rawr.ae_focus_share", value) > 0)
            return std::clamp(float(std::atoi(value)), 0.0f, 100.0f) / 100.0f;
        return 0.4f;
    }();
    return share;
}

bool SessionFrameCallbacks::rawrAeEngaged() const {
    const auto* controller = engine_->cameraControls_.controller();
    return controller && controller->rawrAeContext().engaged;
}

void SessionFrameCallbacks::updateRawrAe(const image_scopes::SceneExposureStatsData* stats, float clipLuma,
                                         const rawrcam::metadata::FrameMetadataSnapshot& metadata,
                                         std::uint64_t timestampNs) {
    namespace ae = rawrcam::color::rawr_ae;
    auto* controller = engine_->cameraControls_.controller();
    if (!controller) return;
    const auto context = controller->rawrAeContext();
    // Night Astro's probe (Dec 9): every viewfinder frame's brightness, also when rawr AE isn't running (Night sets
    // a manual exposure; the viewfinder runs it at 1/5 s with the ISO raised for the rest).
    if (stats && clipLuma > 0.0f && !(metadata.optimizedStillRequestId && *metadata.optimizedStillRequestId != 0)) {
        if (const auto e = rawrFrameExposure(metadata, context.reportedPerRequest)) {
            const auto key = rawrcam::color::sceneKeyEv(stats->weightedBins);
            const auto p90 = rawrcam::color::scenePercentileEv(stats->weightedBins, 0.9f);
            if (key && p90) {
                std::lock_guard<std::mutex> probeLock(probeMutex_);
                probe_ = NightProbe{timestampNs, e->shutterNs, e->iso, *key, *p90, std::log2(clipLuma), true};
            }
        }
    }
    std::lock_guard<std::mutex> lock(rawrAeMutex_);
    // A different camera (lens switch, session rebuild) starts over from its first frame.
    const std::uint64_t generation = metadata.cameraContext ? metadata.cameraContext->cameraContextGeneration : 0;
    // X14U (Dec 27): does this frame run the exposure that stays (gViewfinderFramesSettled)? A session on a carried-over
    // exposure never ran the camera's AE: all its frames do (postGainFor shows them at the right brightness).
    if (generation != settledGeneration_) {
        settledGeneration_ = generation;
        cameraAeSeen_ = false;
    }
    if (metadata.aeMode != 0) cameraAeSeen_ = true;
    bool settled = !context.expected || (metadata.aeMode == 0 && !cameraAeSeen_);
    if (!settled && context.engaged && generation == rawrAeCameraGeneration_ && metadata.aeMode == 0 && rawrAe_.primed() &&
        rawrAe_.last()) {
        const auto& request = rawrAe_.last()->request;
        const auto e = rawrFrameExposure(metadata, context.reportedPerRequest);
        settled = e && std::abs(e->logExposure() - std::log2(double(request.shutterNs) * double(request.iso))) < 0.3;
    }
    if (settled) rawrcam::pipeline::gViewfinderFramesSettled.fetch_add(1, std::memory_order_relaxed);
    if (!context.engaged || generation != rawrAeCameraGeneration_) {
        if (rawrAe_.primed()) rawrAe_.reset();
        motionFeed_.restart();
        rawrAeCameraGeneration_ = generation;
        if (!context.engaged) return;
    }
    // One-shot bracket/probe exposures say nothing about the repeating scene.
    if (!stats || !(clipLuma > 0.0f) || (metadata.optimizedStillRequestId && *metadata.optimizedStillRequestId != 0))
        return;
    const auto exposure = rawrFrameExposure(metadata, context.reportedPerRequest);
    if (!exposure) return;
    ae::Settings settings;
    settings.enabled = true;
    settings.mode = ae::Mode(std::clamp(context.mode, 0, 2));
    settings.night = ae::nightLookFromId(context.config.nightLook);
    settings.balanceEv = context.config.balanceEv;
    settings.lockedShutterNs = context.lockedShutterNs;
    settings.lockedIso = context.lockedIso;
    settings.flickerPeriodNs = context.flickerPeriodNs;
    settings.headroomEv = rawrAeHeadroomCapEv();
    // S: the user's shutter, up to what the sensor can do (not the handheld cap).
    const int64_t shutterMax =
        settings.mode == ae::Mode::ShutterPriority ? std::max(context.shutterMaxNs, context.sensorShutterMaxNs)
                                                   : context.shutterMaxNs;
    settings.limits = ae::Limits{context.isoMin,       context.isoMax, context.isoAnalogMax,
                                 context.shutterMinNs, shutterMax,     std::min(context.shutterStartNs, shutterMax),
                                 // Not more than can be shown (Digital Gain "Maximum").
                                 std::min(context.config.maxDigitalGainEv, ae::Controller::kMaxResidualEv)};
    // X14U (Dec 25): BALANCE > Motion: Balanced while the scene is still, up to two stops faster while something moves.
    if (settings.mode == ae::Mode::Auto && !context.video && motionFeed_.wanted()) {
        motionFeed_.noteShutter(exposure->shutterNs);
        settings.balanceEv = motionFeed_.balanceEv(rawrAe_.last(), settings, controller->exposureHeld(), engine_->viewfinderZoom());
    }
    ae::FrameObservation f{stats->weightedBins, std::log2(clipLuma), exposure->logExposure(), exposure->shutterNs,
                           exposure->iso, metadata.aperture.value_or(0.0f), timestampNs};
    static_assert(image_scopes::kSceneChannelClip == ae::kChannelClip);
    f.channelBins = stats->channelBins;
    // A spot's bins cover the tapped area only; the night look judges the frame.
    if (context.spotActive) f.frameLogMeanEv = image_scopes::sceneFrameLogMeanEv(*stats);
    // Matrix leans its key toward the focus area (empty bins when there is none).
    if (!context.spotActive && context.config.metering == 0) {
        f.focusBins = stats->focusBins;
        f.focusShare = rawrAeFocusShare();
    }
    // A tapped spot meters with the default highlight handling.
    const auto meterPolicy = context.spotActive ? ae::MeterPolicy{} : ae::meterPolicyFor(context.config.metering);
    std::optional<ae::Step> step;
    if (controller->exposureHeld()) step = rawrAe_.hold(settings, context.userEv);
    else rawrAe_.releaseHold();
    if (!step)
        step = rawrAe_.update(f, settings, context.userEv, meterPolicy,
                              ae::filterPolicyForSpeed(context.video ? 0 : context.config.speed));
    controller->setRawrAeSettled(rawrAe_.settled());
    if (step) {
        controller->setRawrAeRequest(step->request.shutterNs, step->request.iso, step->request.digitalGainEv,
                                     float(step->targetLogExposure -
                                           std::log2(double(step->request.shutterNs) * double(step->request.iso))));
        motionFeed_.sendRaised();
        // Dec 16: what the highlights asked for and what the sensor got, when it moves by a quarter stop.
        if (std::abs(step->headroomEv - lastLoggedHeadroomEv_) >= 0.25f) {
            lastLoggedHeadroomEv_ = step->headroomEv;
            __android_log_print(ANDROID_LOG_INFO, "RawrCamCameraNDK",
                                "CAMERA_RAWR_AE_HEADROOM headroom=%.2f cap=%.2f need=%.2f guard=%.2f iso=%d shutterNs=%lld gainEv=%.2f",
                                step->headroomEv, settings.headroomEv, step->metered.highlightNeedEv,
                                step->metered.guardEv, step->request.iso,
                                static_cast<long long>(step->request.shutterNs), step->request.digitalGainEv);
        }
    }
}

void SessionFrameCallbacks::setSceneMotion(bool on) {
    if (on)
        motionFeed_.setUp(
            [this] {
                if (auto* controller = engine_->cameraControls_.controller()) controller->applyRawrAeNow();
            },
            engine_->filesDir_ + "/rawr_motion_log.csv");
    motionFeed_.setWanted(on);
    engine_->monitoringCoordinator_.scopes().setMotionLuma(on);
}

void SessionFrameCallbacks::offerMotionPicture(std::uint32_t slotIndex,
                                               const rawrcam::metadata::FrameMetadataSnapshot& metadata,
                                               std::uint64_t timestampNs) {
    monitoring::MotionPicture picture;
    if (!engine_->monitoringCoordinator_.scopes().consumeMotionLuma(slotIndex, picture)) return;
    if (metadata.optimizedStillRequestId && *metadata.optimizedStillRequestId != 0) return;
    // The middle of the exposure on the gyro's clock.
    std::int64_t toBoot = 0;
    if (!(metadata.cameraContext && metadata.cameraContext->sensorTimestampRealtime)) {
        timespec boot{}, mono{};
        clock_gettime(CLOCK_BOOTTIME, &boot);
        clock_gettime(CLOCK_MONOTONIC, &mono);
        toBoot = std::int64_t(boot.tv_sec - mono.tv_sec) * 1'000'000'000 + (boot.tv_nsec - mono.tv_nsec);
    }
    const float sensorWidth = metadata.cameraContext ? metadata.cameraContext->sensorPhysicalSizeMm[0] : 0.0f;
    const float focal = metadata.focalLengthMm.value_or(0.0f);
    const float pixelsPerRadian = sensorWidth > 0.1f && focal > 0.1f ? focal / sensorWidth * float(picture.width) : 0.0f;
    const auto* controller = engine_->cameraControls_.controller();
    const auto exposure = controller ? rawrFrameExposure(metadata, controller->rawrAeContext().reportedPerRequest) : std::nullopt;
    motionFeed_.offer(std::move(picture), std::int64_t(timestampNs) + toBoot + metadata.exposureTimeNs / 2, pixelsPerRadian,
                      engine_->viewfinderZoom(), exposure ? exposure->logExposure() : 0.0);
}

void SessionFrameCallbacks::publishLookHistogram(const image_scopes::SceneExposureStatsData& stats, float clipLuma,
                                                 float gain) {
    // The meter's bins are log2 of the measured light over [-20, +4) EV, before the render gain; the curves' axis is
    // stops from mid-grey 0.18 after it. Each meter bin goes to the display bin holding its centre.
    constexpr int kIn = static_cast<int>(image_scopes::kSceneExposureBins);
    constexpr float kInWidth = (image_scopes::kSceneExposureMaxEv - image_scopes::kSceneExposureMinEv) / float(kIn);
    const float shift = std::log2(std::max(gain, 1e-6f)) - std::log2(0.18f);
    constexpr float kOutWidth = (kLookHistogramMax - kLookHistogramMin) / float(kLookHistogramBins);
    std::vector<float> out(4 * kLookHistogramBins + 5, 0.0f);
    bool any = false;
    for (int ch = 0; ch < 4; ++ch) {
        const std::uint32_t* bins = stats.displayBins + ch * kIn;
        double total = 0.0;
        for (int b = 0; b < kIn; ++b) total += bins[b];
        if (!(total > 0.0)) continue;
        any = true;
        for (int b = 0; b + 1 < kIn; ++b) {
            if (bins[b] == 0u) continue;
            const float stops = image_scopes::kSceneExposureMinEv + (float(b) + 0.5f) * kInWidth + shift;
            const int o = static_cast<int>(std::floor((stops - kLookHistogramMin) / kOutWidth));
            out[ch * kLookHistogramBins + std::clamp(o, 0, kLookHistogramBins - 1)] += float(double(bins[b]) / total);
        }
        out[4 * kLookHistogramBins + ch] = float(double(bins[kIn - 1]) / total);
    }
    out[4 * kLookHistogramBins + 4] = clipLuma > 0.0f ? std::log2(clipLuma) + shift : kLookHistogramMax;
    std::lock_guard<std::mutex> lock(lookHistogramMutex_);
    if (any) lookHistogram_ = std::move(out);
}

float SessionFrameCallbacks::postGainFor(const rawrcam::metadata::FrameMetadataSnapshot& metadata) {
    // rawr AE: the frame is shown at the smoothed target, whatever exposure
    // the sensor actually delivered (latency, integer ISO, flicker steps,
    // digital gain past the analog maximum). Camera2's post-RAW boost is not
    // used: AE OFF frames carry none, and the target already includes it.
    // A tagged one-shot still at the repeating exposure gets the same gain
    // (photo = viewfinder, digital gain included); bracket frames keep their
    // own exposure for the merge.
    // X14U (Dec 27): the first frames of a session on a carried-over exposure, before rawr AE has metered one: shown as
    // bright as the last session was. Without it they came up to 4 stops too dark where the ISO was at its end.
    if (const auto* controller = engine_->cameraControls_.controller();
        controller && metadata.aeMode == 0 && !(metadata.optimizedStillRequestId && *metadata.optimizedStillRequestId != 0)) {
        const auto context = controller->rawrAeContext();
        const std::uint64_t generation = metadata.cameraContext ? metadata.cameraContext->cameraContextGeneration : 0;
        if (context.seedGeneration != 0 && context.seedGeneration == generation) {
            std::lock_guard<std::mutex> lock(rawrAeMutex_);
            if (const auto exposure = rawrFrameExposure(metadata, context.reportedPerRequest);
                exposure && !(rawrAe_.primed() && rawrAeCameraGeneration_ == generation))
                return std::clamp(float(std::exp2(context.seedShownLog - exposure->logExposure())), 1.0f / 4.0f,
                                  tonemap::kMaxAePostGain);
        }
    }
    if (rawrAeEngaged()) {
        const auto* controller = engine_->cameraControls_.controller();
        const auto exposure = rawrFrameExposure(metadata, controller->rawrAeContext().reportedPerRequest);
        const bool tagged = metadata.optimizedStillRequestId && *metadata.optimizedStillRequestId != 0;
        std::lock_guard<std::mutex> lock(rawrAeMutex_);
        const auto& last = rawrAe_.last();
        const bool atRepeating = !tagged || (exposure && last &&
                                             std::abs(exposure->logExposure() - std::log2(double(last->request.shutterNs) *
                                                                                         double(last->request.iso))) < 0.15);
        if (exposure && atRepeating) {
            if (const auto residual = rawrAe_.residualEvFor(metadata.timestampNs, exposure->logExposure()))
                return std::clamp(std::exp2(*residual), 1.0f / 16.0f, tonemap::kMaxAePostGain);
        }
    }
    // Camera2 boost (100 == 1x) shaped by the user cap + HighlightProtection
    // knee width. Both live on SessionEngine so preview/stills share one
    // choke point.
    const float gain = rawrcam::color::effectiveAePostGain(metadata.postRawSensitivityBoost, engine_->maxAePostGain(),
                                                           engine_->postGainKneeWidthEv());
    // M with a shutter past the viewfinder cap: the viewfinder runs the cap at
    // raised ISO; where ISO ran out, show the rest as gain (capture = preview).
    if (const auto* controller = engine_->cameraControls_.controller();
        controller && metadata.aeMode == 0 && !(metadata.optimizedStillRequestId && *metadata.optimizedStillRequestId != 0)) {
        const auto context = controller->rawrAeContext();
        const auto exposure = rawrFrameExposure(metadata, context.reportedPerRequest);
        if (context.manualActive && exposure && context.manualExposureNs > 0 && context.manualIso > 0) {
            const double deficit = double(context.manualExposureNs) * double(context.manualIso) /
                                   (exposure->shutterNs * exposure->iso);
            if (deficit > 1.01) return std::clamp(gain * float(deficit), 1.0f / 16.0f, tonemap::kMaxAePostGain);
        }
    }
    return gain;
}

void SessionFrameCallbacks::applyAutoKey(tonemap::TonemapParams& tone,
                                         const rawrcam::metadata::FrameMetadataSnapshot& metadata) {
    // The noise limit assumes the next photo's merge, so the viewfinder shows
    // the lift the photo will get.
    const auto noise = SessionEngine::liftNoiseFor(metadata, tone.aePostGain * std::exp2(tone.exposureEV),
                                                   engine_->expectedMergeFrames());
    engine_->noteLiftNoise(noise);
    engine_->applyAutoKey(tone, noise);
}

std::array<float, 4> SessionFrameCallbacks::sceneMeteringSpot() {
    const auto* controller = engine_->cameraControls_.controller();
    if (!controller) return {};
    const auto context = controller->rawrAeContext();
    if (!context.engaged) return {};
    if (!context.spotActive) {
        // Digital zoom: meter only what the photo will hold (the centred window).
        const float zoom = engine_->viewfinderZoom();
        if (zoom <= 1.001f) return {};
        const float half = 0.5f / zoom;
        return {0.5f - half, 0.5f - half, 0.5f + half, 0.5f + half};
    }
    // The Camera2 spot region's footprint: 1/8 of each dimension.
    constexpr float kHalf = 1.0f / 16.0f;
    const float cx = std::clamp(context.spotX, kHalf, 1.0f - kHalf);
    const float cy = std::clamp(context.spotY, kHalf, 1.0f - kHalf);
    return {cx - kHalf, cy - kHalf, cx + kHalf, cy + kHalf};
}

uint32_t SessionFrameCallbacks::sceneMeteringWeighting() {
    const auto* controller = engine_->cameraControls_.controller();
    if (!controller) return 0;
    const auto context = controller->rawrAeContext();
    if (!context.engaged) return 0;
    // Highlight-weighted keeps matrix weighting; it changes the policy only.
    const int m = context.config.metering;
    return m == 1 || m == 2 ? uint32_t(m) : 0u;
}

std::array<float, 4> SessionFrameCallbacks::sceneMeteringFocus() {
    const auto* controller = engine_->cameraControls_.controller();
    if (!controller) return {};
    const auto context = controller->rawrAeContext();
    // Matrix only: a spot meters the tapped area itself, the averages and
    // highlight-weighted keep their whole-frame meaning.
    if (!context.engaged || context.spotActive || context.config.metering != 0 || !context.focusArea) return {};
    return *context.focusArea;
}

bool SessionFrameCallbacks::sceneKeyMeteringEnabled() {
    return lookHistogramActive_.load(std::memory_order_relaxed) || autoKeyMeteringEnabled();
}

bool SessionFrameCallbacks::autoKeyMeteringEnabled() {
    return nightProbeActive_.load(std::memory_order_relaxed) || rawrAeEngaged() || (engine_->autoKeyMode() != rawrcam::color::AutoKeyMode::Off &&
                                                   !engine_->sceneReferredRender_.load(std::memory_order_relaxed));
}

std::optional<rawrcam::pipeline::FrameDiagnosticsPort::SceneKeyFeedback> SessionFrameCallbacks::updateSceneKey(
    std::uint32_t slotIndex, const rawrcam::metadata::FrameMetadataSnapshot& metadata, std::uint64_t timestampNs,
    bool recording) {
    static_assert(image_scopes::kSceneExposureBins == rawrcam::color::kSceneKeyBins);
    static_assert(image_scopes::kSceneExposureMinEv == rawrcam::color::kSceneKeyMinEv);
    static_assert(image_scopes::kSceneExposureMaxEv == rawrcam::color::kSceneKeyMaxEv);
    const auto stats = engine_->monitoringCoordinator_.scopes().consumeSceneExposure(slotIndex);
    if (motionFeed_.wanted()) offerMotionPicture(slotIndex, metadata, timestampNs);
    updateRawrAe(stats ? &*stats : nullptr, engine_->monitoringCoordinator_.scopes().sceneClipLuma(slotIndex), metadata,
                 timestampNs);
    if (stats && lookHistogramActive_.load(std::memory_order_relaxed) &&
        !(metadata.optimizedStillRequestId && *metadata.optimizedStillRequestId != 0))
        publishLookHistogram(*stats, engine_->monitoringCoordinator_.scopes().sceneClipLuma(slotIndex), postGainFor(metadata));
    const auto mode = engine_->autoKeyMode();
    if (mode == rawrcam::color::AutoKeyMode::Off || !autoKeyMeteringEnabled()) {
        autoKeySmoother_.reset();
        keySmoother_.reset();
        highlightSmoother_.reset();
        std::lock_guard<std::mutex> lock(engine_->autoKeyMutex_);
        engine_->autoKeyCurve_ = {};
        return std::nullopt;
    }
    // X14U Pano: a set holds frame 1's curve.
    if (engine_->autoKeyHeld_.load(std::memory_order_relaxed)) return std::nullopt;
    // One-shot bracket/probe exposures must not move the repeating-scene curve.
    if (!stats || (metadata.optimizedStillRequestId && *metadata.optimizedStillRequestId != 0)) return std::nullopt;
    const auto keyEv = rawrcam::color::sceneKeyEv(stats->weightedBins);
    if (!keyEv) return std::nullopt;
    // Like the render gain it predicts.
    const float halGain = postGainFor(metadata);
    const auto highEv = rawrcam::color::scenePercentileEv(stats->weightedBins, 0.95f);
    if (!highEv) return std::nullopt;
    auto curve = rawrcam::color::autoKeyCurve(*keyEv, *highEv, halGain, rawrcam::color::autoKeyPolicy(mode));
    // rawr AE placed a dim scene deliberately low (night look): AutoKey's
    // lift gives that offset back first, so it never lifts the night away.
    {
        std::lock_guard<std::mutex> lock(rawrAeMutex_);
        if (rawrAe_.primed() && rawrAe_.last())
            curve.liftEv = std::max(0.0f, curve.liftEv + rawrAe_.last()->metered.nightOffsetEv);
    }
    curve.liftEv = autoKeySmoother_.update(curve.liftEv, timestampNs, recording);
    curve.keyEv = keySmoother_.update(curve.keyEv, timestampNs, recording);
    curve.highlightEv = highlightSmoother_.update(curve.highlightEv, timestampNs, recording);
    curve.liftEv = std::min(curve.liftEv, tonemap::adaptiveToneMaxLift(curve));
    {
        std::lock_guard<std::mutex> lock(engine_->autoKeyMutex_);
        engine_->autoKeyCurve_ = curve;
    }
    return SceneKeyFeedback{*keyEv, curve.liftEv};
}

void SessionFrameCallbacks::advanceStill() { engine_->capture_.single().advance(); }
bool SessionFrameCallbacks::isStillCaptureRequested() {
    // Burst pre-capture takes frames through the same claim / copy path as a still.
    return engine_->capture_.single().captureRequested() || engine_->capture_.single().precaptureArmed();
}
bool SessionFrameCallbacks::isFullSizeStillCopy(const rawrcam::metadata::FrameMetadataSnapshot& metadata) {
    return engine_->isFullSizeStillCopy(metadata);
}
void SessionFrameCallbacks::observeFullSizeStillCopy(const rawrcam::metadata::FrameMetadataSnapshot& metadata,
                                                     const rawrcam::color::FrameColorTransform& color) {
    engine_->observeFullSizeBurstFrame(metadata, color);
}
bool SessionFrameCallbacks::fullSizeStillPending() { return engine_->fullSizeStillPending(); }
bool SessionFrameCallbacks::deferSubmittedFrame(const rawrcam::metadata::FrameMetadataSnapshot& metadata,
                                                const rawrcam::color::FrameColorTransform& colorState,
                                                const tonemap::TonemapParams& tonemapParams, float aePostGain,
                                                bool filmEnabled, const spektrafilm_native::FilmLook& filmLook) {
    // The processing worker may still hold frames that arrived before the
    // shutter was accepted. Do not let queue delay turn one into the photo.
    if (!engine_->capture_.acceptsStillTimestamp(metadata.timestampNs)) return false;
    auto tone = tonemapParams;
    engine_->applyAutoKey(tone, SessionEngine::liftNoiseFor(metadata, aePostGain * std::exp2(tone.exposureEV), 1u));
    // A full-size still's binned copy: the photo is the full-size frame.
    if (auto fullSize = engine_->claimFullSizeStill(metadata)) {
        auto full = metadata;
        full.cameraContext = std::move(fullSize);
        return engine_->capture_.single().deferSubmittedFrame(full, colorState, tone, aePostGain, filmEnabled,
                                                              filmLook);
    }
    if (engine_->fullSizeStillsOnly()) return false;
    return engine_->capture_.single().deferSubmittedFrame(metadata, colorState, tone, aePostGain, filmEnabled,
                                                          filmLook);
}
bool SessionFrameCallbacks::beginDeferredSnapshot(AImage* imageLease, AHardwareBuffer* ahb, std::uint64_t timestampNs,
                                                  int acquireFenceFd) {
    if (engine_->fullSizeStillClaimed(timestampNs)) return engine_->snapshotFullSizeStill(imageLease, timestampNs);
    return engine_->capture_.single().beginDeferredSnapshot(imageLease, ahb, timestampNs, acquireFenceFd);
}

void SessionFrameCallbacks::discardScopesSlot(std::uint32_t slotIndex) {
    engine_->monitoringCoordinator_.scopes().discardFrameSlot(slotIndex);
}
void SessionFrameCallbacks::retireScopesSlot(std::uint32_t slotIndex) {
    engine_->monitoringCoordinator_.scopes().retireFrameSlot(slotIndex);
}
std::optional<rawrcam::pipeline::FrameDiagnosticsPort::RenderedFeedback> SessionFrameCallbacks::consumeExposureFeedback(
    std::uint32_t slotIndex) {
    const auto feedback = engine_->monitoringCoordinator_.scopes().consumeExposureFeedback(slotIndex);
    if (!feedback) return std::nullopt;
    if (lookHistogramActive_.load(std::memory_order_relaxed) && feedback->sampleCount > 0) {
        std::vector<float> result(kLookResultBins + 1, 0.0f);
        const float n = float(feedback->sampleCount);
        for (int b = 0; b < 256; ++b)
            result[size_t(std::min(kLookResultBins - 1, b * kLookResultBins / 256))] += float(feedback->bins[b]) / n;
        result[kLookResultBins] = feedback->anyChannelClippedFraction;
        std::lock_guard<std::mutex> lock(lookHistogramMutex_);
        lookResult_ = std::move(result);
    }
    RenderedFeedback out;
    out.lumaP50 = feedback->lumaP50;
    out.lumaP95 = feedback->lumaP95;
    out.lumaP99 = feedback->lumaP99;
    out.brightFraction90 = feedback->brightFraction90;
    out.brightFraction96 = feedback->brightFraction96;
    out.anyChannelClippedFraction = feedback->anyChannelClippedFraction;
    return out;
}
bool SessionFrameCallbacks::overlayNeedsRawState() { return engine_->monitoringCoordinator_.overlay().needsRawState(); }
void SessionFrameCallbacks::recordAuditFrame(const rawrcam::metadata::FrameMetadataSnapshot& metadata,
                                             const rawrcam::color::FrameColorTransform& colorState) {
    if (engine_->frameAuditWriter_) {
        engine_->frameAuditWriter_->recordCompletedFrame(metadata, colorState);
    }
}
void SessionFrameCallbacks::integrityComplete(std::uint32_t slotIndex) {
    engine_->rawIntegrityProbe_.complete(slotIndex);
}

bool SessionFrameCallbacks::cpuCopyNeedsSample() {
    return engine_->focusSweep_.needsSample() || rawrcam::camera::farFocusFeed().wanted() || engine_->starPeak_.needsSample() || engine_->rawCpuCopyProbe_.needsSample();
}
rawrcam::pipeline::FrameDiagnosticsPort::CpuCopyOutcome SessionFrameCallbacks::sampleCpuCopy(
    AImage* image, AHardwareBuffer* ahb, int acquireFenceFd, std::uint64_t timestampNs,
    const rawrcam::metadata::FrameMetadataSnapshot& metadata) {
    int fenceFd = acquireFenceFd;
    if (engine_->focusSweep_.needsSample()) {
        (void)engine_->focusSweep_.sample(image, ahb, acquireFenceFd, metadata, &fenceFd);
        return CpuCopyOutcome{fenceFd == -2, true, fenceFd};
    }
    if (auto& feed = rawrcam::camera::farFocusFeed(); feed.wanted()) {
        double detail = 0.0;
        if (engine_->focusSweep_.measure(image, ahb, acquireFenceFd, metadata, feed.rect(), &fenceFd, detail) &&
            metadata.focusDistanceDiopters)
            feed.add({metadata.timestampNs, *metadata.focusDistanceDiopters, detail});
        return CpuCopyOutcome{fenceFd == -2, true, fenceFd};
    }
    // Night star peaking (Dec 18): the loupe's area only, while Night's loupe is open on a sky plan. A frame it skips
    // (the lens still moving) is no probe miss: reported as sampled.
    if (engine_->starPeak_.needsSample()) {
        (void)engine_->starPeak_.sample(image, ahb, acquireFenceFd, metadata, &fenceFd);
        return CpuCopyOutcome{fenceFd == -2, true, fenceFd};
    }
    const bool copied = engine_->rawCpuCopyProbe_.sample(image, ahb, acquireFenceFd, timestampNs, &fenceFd);
    return CpuCopyOutcome{fenceFd == -2, copied, fenceFd};
}

void SessionFrameCallbacks::configureMultiframe(uint32_t width, uint32_t height, uint32_t cfa) {
    engine_->starPeak_.setCfa(cfa);
    engine_->focusSweep_.setCfa(cfa);
    engine_->capture_.multiframe().configure(width, height, cfa);
}
void SessionFrameCallbacks::resetMultiframe() noexcept { engine_->capture_.multiframe().reset(); }
void SessionFrameCallbacks::shutdownMultiframe() noexcept { engine_->capture_.multiframe().shutdown(); }
bool SessionFrameCallbacks::multiframeEnabled() const noexcept {
    return engine_->capture_.multiframe().experimentalMultiframeEnabled();
}
void SessionFrameCallbacks::recordMultiframeFrame(VkCommandBuffer command, VkImage rawCopy, uint64_t timestampNs,
                                                  const metadata::FrameMetadataSnapshot& metadata,
                                                  const color::FrameColorTransform& color) {
    engine_->capture_.multiframe().recordFrame(command, rawCopy, timestampNs, metadata, color);
}
bool SessionFrameCallbacks::recordMultiframeFrameWith(VkCommandBuffer command,
                                                      const std::function<void(VkCommandBuffer, VkImage)>& copy,
                                                      uint64_t timestampNs,
                                                      const metadata::FrameMetadataSnapshot& metadata,
                                                      const color::FrameColorTransform& color) {
    return engine_->capture_.multiframe().recordFrameWith(command, copy, timestampNs, metadata, color);
}
void SessionFrameCallbacks::retireMultiframeFrame(uint64_t timestampNs) noexcept {
    engine_->capture_.multiframe().retireFrame(timestampNs);
}

bool SessionFrameCallbacks::detachedCaptureActive() const noexcept { return engine_->hqStillDetachedWorkActive(); }
void SessionFrameCallbacks::resetStillProcessing() noexcept { engine_->capture_.single().resetHqProcessing(); }
void SessionFrameCallbacks::configureStillSnapshot(uint32_t width, uint32_t height, uint64_t generation) {
    engine_->capture_.single().configureRawSnapshot(width, height, generation);
}
void SessionFrameCallbacks::commitMultiframeFrame(uint64_t timestampNs) noexcept {
    engine_->capture_.multiframe().commitFrame(timestampNs);
}
void SessionFrameCallbacks::discardMultiframeFrame(uint64_t timestampNs) noexcept {
    engine_->capture_.multiframe().discardFrame(timestampNs);
}
}  // namespace rawrcam::session
