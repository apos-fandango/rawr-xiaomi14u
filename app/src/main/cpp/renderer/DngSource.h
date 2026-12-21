#pragma once
#include <tinydng.h>

#include <array>
#include <cstdint>
#include <functional>
#include <mutex>
#include <optional>
#include <string>
#include <vector>

#include "SourceCaptureExif.h"
#include "color/DcpProfile.h"

namespace rawrcam::renderer {
// Pixel coordinates always refer to the uncropped, unrotated sensor raster.
class DngSource {
   public:
    explicit DngSource(const std::string& path);
    ~DngSource();
    DngSource(const DngSource&) = delete;
    DngSource& operator=(const DngSource&) = delete;
    const tinydng_image_info& info() const { return *image_; }
    std::vector<uint16_t> read(uint32_t x, uint32_t y, uint32_t w, uint32_t h);
    std::vector<float> normalized(uint32_t x, uint32_t y, uint32_t w, uint32_t h, bool shading);
    // normalized() for one sensor sample, given its read() value: callers
    // that sample sparse sites skip the full-band arithmetic.
    float normalizedSample(uint16_t raw, uint32_t sx, uint32_t sy, bool shading) const;
    void prepareBinned(const std::string& path, bool shading, const std::function<void()>& check);
    // The file's gain maps (what normalized() applies with shading on) sampled on a gridW x gridH grid spanning the raster,
    // interleaved [R, G even row, G odd row, B] per point like Camera2's lens-shading map. Empty when the file has no gain map.
    std::vector<float> shadingGrid(uint32_t gridW, uint32_t gridH) const;
    std::vector<float> binnedNormalized(uint32_t x, uint32_t y, uint32_t w, uint32_t h, bool shading);
#ifndef NDEBUG
    // An offline replay may replace the pre-shading CFA while retaining all
    // metadata and the remaining production render stages of the source DNG.
    void setReplayCfa(const std::string& path);
#endif
    std::array<uint32_t, 4> crop{};  // x,y,width,height
    std::array<double, 4> black{};
    // DNG NoiseProfile ([S,O] per CFA channel, row-major 2x2) + white level
    // for profiled denoise. A 6-value R,G,B pair profile is expanded to the four sites by CFA phase.
    // Count 0 = absent (denoise resolves to off).
    std::array<double, 8> noiseProfile{};
    uint16_t noiseProfileCount = 0;
    double whiteLevel = 0.0;
    // X14U (Dec 14): EV a Rawr bracket RAW merge adds above its reference frame (0 = not a merge).
    double mergeHeadroomEv = 0.0;
    std::array<float, 3> wb{1, 1, 1};
    std::array<float, 9> cameraToSrgb{};  // row-major, applied after wb
    color::DcpProfilePtr dcpProfile;
    float dcpWeight1 = 1.0f;
    uint32_t cfa = 0;
    uint32_t orientation = 1;
    std::string provenance;
    bool rawr = false;
    // Capture EXIF carried by the source DNG (image IFD, then IFD0), when
    // present. All optional so tagless files still render (the JPEG writer
    // omits absent tags, as on stills). Aperture prefers FNumber over APEX.
    const SourceCaptureExif& captureExif() const { return captureExif_; }
    std::optional<std::int64_t> exposureTimeNs() const { return captureExif_.exposureTimeNs; }
    std::optional<std::int32_t> sensitivity() const { return captureExif_.sensitivity; }
    std::optional<float> aperture() const { return captureExif_.fNumber; }
    size_t memoryPeak() const { return tinydng_context_memory_peak(context_); }

   private:
    const float* binCache_ = nullptr;
    size_t binCacheBytes_ = 0;
    std::string binCachePath_;
    tinydng_context* context_ = nullptr;
    tinydng_document* document_ = nullptr;
    const tinydng_image_info* image_ = nullptr;
    size_t index_ = 0;
    SourceCaptureExif captureExif_;
    bool rawCacheRequired_ = false;
    std::string rawCachePath_;
    const uint16_t* rawCache_ = nullptr;
    size_t rawCacheBytes_ = 0;
    // read() may run on several binning workers: guards the lazy raw-cache
    // build and tinydng region decodes.
    std::mutex decodeMutex_;
    void ensureRawCache();
#ifndef NDEBUG
    std::vector<float> replayCfa_;
#endif
};
}  // namespace rawrcam::renderer
