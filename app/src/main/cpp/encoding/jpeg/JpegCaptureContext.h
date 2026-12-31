#pragma once

#include <array>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <optional>
#include <string>

#include "encoding/OutputAspect.h"
#include "color/UltraHdrParams.h"
#include "encoding/LensMetadata.h"
#include "encoding/OutputFd.h"
#include "metadata/GpsMetadata.h"
#include "metadata/LevelMetadata.h"

namespace rawrcam::encoding::jpeg {

enum class ChromaSubsampling : std::uint8_t {
    Yuv444 = 0,
    Yuv422 = 1,
    Yuv420 = 2,
};

// Primaries the JPEG pixels are encoded in (transfer is always sRGB). Set only when the render really produced them.
enum class OutputGamut : std::uint8_t {
    SRgb = 0,
    DisplayP3 = 1,
};

// UltraHDR (JPEG_R) output intent. Disabled by default; the file stays a
// legacy SDR JPEG. When enabled, StillImageRenderer records a full-res
// recovery map on GPU (multi-channel RGB by default, preserving hue) and
// this writer dual-encodes + muxes (MPF + GContainer XMP + hdrgm +
// ISO 21496-1). Log2 fields mirror
// gainmap::GainmapParams; use toGainmapParams() so render and mux can never
// drift apart field-by-field.

// Dec 15: EXIF ISO: the user's ISO when the press carried one (stored negative), else the sensor's report.
inline std::int32_t exifIsoFor(std::int32_t preset, std::int32_t reported) { return preset < 0 ? -preset : reported; }

struct JpegCaptureContext {
    // Owned destination; moves to JpegCaptureWriter, which closes it on every outcome.
    OutputFd outputFd;
    std::optional<rawrcam::color::GainMapFitResult> fittedGainMap;
    int deviceRotationDegrees = 0;
    std::int64_t wallClockUnixMillis = 0;
    std::int16_t utcOffsetMinutes = 0;
    std::string deviceMake;
    std::string deviceModel;
    std::string displayName;
    std::optional<tinydng_gps> gps;
    std::optional<rawrcam::metadata::CaptureLevel> level;
    std::optional<std::array<uint8_t, 4>> sourceExifVersion;
    int quality = 98;
    // Photo aspect ratio (long:short); 0 = uncropped. See encoding/OutputAspect.h.
    float cropAspect = 0.0f;
    // Digital zoom crop factor (1 = none); upscaleZoom resizes the crop back to the uncropped size.
    float cropZoom = 1.0f;
    bool upscaleZoom = true;
    // X14U: the render is Rexolution's image of the zoom's part (set by the merge job; not journaled).
    std::optional<RefinedZoom> refinedZoom;
    // X14U "25MP": scale a full-size (50 MP) still's JPEG to half the area at the end (see OutputAspect.h).
    bool halfArea = false;
    // Filled by the writer when it scaled: the size before (for the description note).
    std::uint32_t halfAreaFromWidth = 0, halfAreaFromHeight = 0;
    ChromaSubsampling subsampling = ChromaSubsampling::Yuv420;
    // Requested by the app; the capture job resolves it (film/log renders stay sRGB) before rendering.
    OutputGamut outputGamut = OutputGamut::SRgb;
    rawrcam::color::UltraHdrParams ultraHdr;
    std::string rendererDisplayName;
    // Processing provenance for EXIF; these values do not control development.
    bool appliedLensShadingCorrection = false;
    uint32_t appliedFccSteps = 1;
    // Frozen per-frame metadata filled after the same RAW snapshot used by DNG is captured.
    std::uint16_t exifOrientation = 1;
    std::int64_t exposureTimeNs = 0;
    // Dec 15: below 0 before capture = the ISO the user set (I / M, the ruler's value, digital gain included),
    // written to EXIF in place of the sensor's report (kept this way so the capture journal's layout stays).
    std::int32_t sensitivity = 0;
    // X14U (Dec 24, user): with digital gain in that ISO, the sensor's part as plain text for EXIF UserComment, e.g.
    // "Sensor ISO 800 (DCG) + 2.0 EV digital gain". Not journaled (a recovered job just goes without it).
    std::string isoGainNote;
    // X14U (Dec 24): rawr AE (A / S / Auto) took the press: EXIF ISO = the frame's sensor ISO x the photo's AE gain,
    // set where the gain is known (applyRawrAeIso). isoDcg: the route read the sensor in DCG. Not journaled.
    bool isoFromRawrAe = false;
    bool isoDcg = false;
    // X14U flash (Dec 5): EXIF Flash (0x9209): 1 fired, 0 not; unset when the camera didn't report it.
    std::optional<std::uint16_t> exifFlash;
    std::optional<float> aperture;
    std::optional<float> focalLengthMm;
    std::optional<std::array<std::uint32_t, 2>> digitalZoomRatio;
    // Transient capture-only input, copied from the pinned frame in the processing
    // lane. Lens strings/35mm equivalent are built later by the encoder worker.
    // Not journaled: recovery repopulates it from the persisted camera context.
    std::optional<std::array<float, 2>> captureSensorSizeMm;
    LensIdentityOptics captureLensOptics;
    std::int32_t captureLensFacing = -1;
    // Re-rendered DNGs preserve source lens metadata instead of generating names.
    std::optional<std::uint16_t> focalLength35mm;
    std::optional<std::array<double, 4>> lensSpecification;
    std::optional<double> apertureValue;
    std::optional<double> maxApertureValue;
    std::string lensMake;
    std::string lensModel;
    std::string lensSerial;
    // Source capture time on re-renders; DateTime remains export time.
    bool preserveSourceTime = false;
    std::string dateTimeOriginal;  // "YYYY:MM:DD HH:MM:SS"
    std::string dateTimeDigitized;
    std::string offsetTimeOriginal;
    std::string subsecTimeOriginal;
    std::string offsetTimeDigitized;
    std::string subsecTimeDigitized;

    // Frozen public metadata. Keep implementation-specific algorithm names out of this report.
    std::string imageDescription;
    // Kotlin-built film block (stock/paper names + values), empty when film
    // was off at shutter time. Spliced into the description when the shot
    // rendered through film.
    std::string filmDescription;
    double demosaicMs = 0.0;
    double colorProcessingMs = 0.0;
    double highlightReconstructionMs = 0.0;
    double refinementMs = 0.0;
    double tonemapMs = 0.0;
    double lookStageMs = 0.0;  // look engine: Local tone + Dehaze
    double denoiseMs = 0.0;
    double gainmapMs = 0.0;
    // Filled after rendering (not persisted): defringe + Inpaint Opposed tone
    // time, the effective highlight stage (-1 unknown, 0 off, 1 colour
    // propagation, 2 Inpaint Opposed) and whether defringe ran.
    double postTailMs = 0.0;
    double captureSharpenMs = 0.0;  // Wall time; excludes reused Renderer cache work.
    bool captureSharpenCached = false;
    int highlightStage = -1;
    bool defringeEnabled = false;
    double renderTotalMs = 0.0;
    // Wall-clock attribution of renderTotalMs so EXIF parts sum to the
    // total: pre-submit setup, submit→fence gaps beyond the GPU ranges,
    // post-fence readback + checksum.
    double renderSetupMs = 0.0;
    // Breakdown only (already inside demosaicMs / renderSetupMs).
    double demosaicSetupMs = 0.0;
    double renderEngineBuildMs = 0.0;
    double queueGapsMs = 0.0;
    double readbackMs = 0.0;
    // True when the shot rendered through film (tonemapMs then measures the
    // film record); EXIF labels the stage accordingly.
    bool filmRendered = false;
    // Reserved completion provenance. Memory fallback bypasses this writer
    // and emits the corresponding DNG-substitution outcome directly.
    bool filmFallbackMemory = false;

    // Multiframe TIMINGS assembly (writer-side). Set only by the multiframe
    // path; single-frame keeps the legacy block byte-identical. All stage
    // times in ms; multiframeTimingsBlock is preformatted in run().
    bool hasMultiframeTimings = false;
    std::string multiframeTimingsBlock;
    double multiframeTotalMs = 0.0;
    double mfBaseReadMs = 0.0;
    double mfProjectMs = 0.0;
    double mfRgbPrepMs = 0.0;
    bool mfDirectRgb = false;
    // Multiframe: when the capture was accepted (burst save and queue wait happen between this and the stages above).
    std::chrono::steady_clock::time_point acceptedAt{};
};

// X14U (Dec 24, user's DCG DNG: sensor ISO 800, BaselineExposure +2.82 EV; the JPEG said 10868 from rawr AE's
// request-scale ISO 3200): with rawr AE, the JPEG's ISO is the photo's, the frame's reported sensor ISO times the
// AE gain the render applied (digital gain past the sensor and AE's residual), and the UserComment says how.
// Call after c.sensitivity holds the frame's report. Gains under ~0.14 EV leave the sensor's ISO alone.
inline void applyRawrAeIso(JpegCaptureContext& c, float aePostGain) {
    if (!c.isoFromRawrAe || c.sensitivity <= 0 || !(aePostGain > 1.1f) || !std::isfinite(aePostGain)) return;
    const std::int32_t sensor = c.sensitivity;
    c.sensitivity = static_cast<std::int32_t>(std::min(65535.0, std::round(double(sensor) * double(aePostGain))));
    char ev[16];
    std::snprintf(ev, sizeof ev, "%.1f", std::log2(double(aePostGain)));
    c.isoGainNote = "Sensor ISO " + std::to_string(sensor) + (c.isoDcg ? " (DCG)" : "") + " + " + ev +
                    " EV digital gain";
}

}  // namespace rawrcam::encoding::jpeg
