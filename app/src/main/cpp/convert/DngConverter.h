#pragma once
// DNG-to-DNG conversion for the renderer's DNG library: lossless re-encode
// at full resolution, and Bayer downscales that keep a CFA DNG (natural 2x
// binning, chained for 4x, plus a per-site resample for the 2.83x step).
// Source metadata is carried; the resolution-dependent parts are rewritten.
#include <tinydng.h>

#include <array>
#include <cstdint>
#include <functional>
#include <string>
#include <vector>

namespace rawrcam::convert {

// done/total output tile rows of the current file. May be empty.
using ConvertProgress = std::function<void(uint32_t done, uint32_t total)>;
// Returns true to abandon the conversion. May be empty.
using ConvertCancelled = std::function<bool()>;

struct ConvertResult {
    bool ok = false;
    bool cancelled = false;
    std::string error;
    uint32_t width = 0, height = 0;
};

struct ConvertOptions {
    std::int64_t wallClockUnixMillis = 0;
    std::int16_t utcOffsetMinutes = 0;
};

// Output size as a fraction of the source pixel count.
enum class DngDownscale {
    Quarter,    // 2x per side (200MP -> 50MP): one natural bin
    Eighth,     // 2.83x per side (200MP -> 25MP): natural bin, then per-site resample
    Sixteenth,  // 4x per side (200MP -> 12.5MP): two natural bins
};

// Full-resolution lossless JPEG re-encode (pixels bit-exact).
ConvertResult recompressDng(const std::string& source, const std::string& destination,
                            const ConvertProgress& progress = {}, const ConvertCancelled& cancelled = {},
                            const ConvertOptions& options = {});

// Downscaled lossless JPEG DNG. 10-bit sources keep the precision binning
// gains as a 4x code scale (WhiteLevel and BlackLevel scale with it).
ConvertResult downscaleDng(const std::string& source, const std::string& destination, DngDownscale scale,
                           const ConvertProgress& progress = {}, const ConvertCancelled& cancelled = {},
                           const ConvertOptions& options = {});

// ---- X14U exposure bracket RAW merge (Dec 13) ----------------------------------------------------------------
// A bracket set's DNGs (same camera, size and CFA) merged into one linear 16-bit CFA DNG with the whole set's range.

// One frame's green at half size ((G1 + G2) / 2 per 2x2 quad), black-subtracted and scaled so 1 = white, and its
// exposure (seconds x ISO / 100) from the EXIF (0 when the EXIF has none).
struct BracketGreen {
    std::vector<float> green;
    uint32_t width = 0, height = 0;
    double exposure = 0.0;
};
bool readBracketGreen(const std::string& path, BracketGreen* out, std::string* error);

struct BracketMergeResult {
    bool ok = false;
    bool cancelled = false;
    std::string error;
    double headroomEv = 0.0;  // range above the reference frame's white
    double clippedPercent = 0.0;  // pixels clipped even in the darkest frame
};

// [exposures]: each frame's exposure relative to the reference (1 = reference). [refToFrame]: per frame, the 3x3
// matrix (row-major) taking full-size reference pixel coordinates to that frame's (identity for the reference).
// The output takes the reference frame's metadata; BaselineExposure carries the added headroom, so an editor opens
// it at the reference frame's brightness.
BracketMergeResult mergeBracketDng(const std::vector<std::string>& paths, const std::vector<double>& exposures,
                                   const std::vector<std::array<double, 9>>& refToFrame, size_t ref,
                                   const std::string& destination, const ConvertProgress& progress = {},
                                   const ConvertCancelled& cancelled = {}, const ConvertOptions& options = {},
                                   // Dec 13: per frame, a half-size (ghostWidth x ghostHeight) mask in the reference's
                                   // place, 1 = moved there: that frame's weight goes (empty / null: none).
                                   const std::vector<std::vector<float>>* ghost = nullptr, uint32_t ghostWidth = 0,
                                   uint32_t ghostHeight = 0);

// ---- X14U night stacks from a run's DNGs (Dec 18, burst viewer) -----------------------------------------------
// A STAR TRAILS / ASTRO / night Timed run's DNGs (same camera, size and CFA) stacked into one CFA DNG with the first
// frame's metadata: star trails (the run's own TrailsStack), Astro (AstroStack: sky aligned on the stars, ground
// fixed) or a plain average (Astro with alignment Off).
struct NightStackOptions {
    int mode = 0;               // 0 star trails, 1 astro (aligned on the stars), 2 average (no alignment)
    bool neutralSet = false;    // white balance for the DNG's AsShotNeutral (a Night preset); else the frame's own
    double neutral[3] = {1, 1, 1};
    // Dec 19 (user: every preset came out green): a white balance as a colour temperature, turned into the camera's
    // neutral with the DNG's own ColorMatrix1/2 (the DNG spec's way); neutral[] is the fallback without them.
    int kelvin = 0;
    std::string tempDir;        // astro / average: the decoded frames are kept here while stacking
    std::string description;    // ImageDescription
    std::function<void(const std::string&)> log;  // star trails: the stack's log lines
};

struct NightStackResult {
    bool ok = false;
    bool cancelled = false;
    std::string error;
    uint32_t frames = 0;
    uint32_t aligned = 0;       // astro: frames aligned on the stars; star trails: frames moved back onto the first
    uint32_t hotPixels = 0;
    uint32_t dropped = 0;       // star trails: frames left out (moved while exposing)
    uint32_t filled = 0;        // star trails: left-out frames rebuilt from their neighbours
};

NightStackResult stackNightDng(const std::vector<std::string>& paths, const std::string& destination,
                               const NightStackOptions& night, const ConvertProgress& progress = {},
                               const ConvertCancelled& cancelled = {}, const ConvertOptions& options = {});

// Raw metadata of a downscaled image. Owns the rewritten opcode parameters.
class BinnedRaw {
   public:
    // Source (sw x sh) -> output (ow x oh); gain is the output code scale.
    bool build(const tinydng_raw_info& source, const tinydng_cfa& cfa, uint32_t sourceWidth,
               uint32_t sourceHeight, uint32_t outputWidth, uint32_t outputHeight, uint16_t gain,
               std::string* error);
    const tinydng_raw_info& raw() const { return raw_; }
    const tinydng_cfa& cfa() const { return cfa_; }

   private:
    tinydng_raw_info raw_{};
    tinydng_cfa cfa_{};
    std::vector<tinydng_opcode> opcodes_;
    std::vector<std::vector<uint8_t>> params_;
};

}  // namespace rawrcam::convert
