#pragma once

#include <cstddef>
#include <cstdint>
#include <vector>

namespace rawrcam::encoding::jpeg {

// Resizes an RGBA8 image (rows `srcPitch` bytes apart) to dstW x dstH with a separable Lanczos-3 filter, on several
// threads. linearLight: the sRGB values are decoded to linear light, filtered there and encoded again, so edges keep
// their brightness (no dark halos, no thinned highlights). Alpha is written opaque. Used to bring a digital-zoom crop
// back to the uncropped size: it adds no detail, it only resamples cleanly.
std::vector<std::uint8_t> resizeRgba8Lanczos3(const std::uint8_t* src, std::uint32_t srcW, std::uint32_t srcH,
                                              std::size_t srcPitch, std::uint32_t dstW, std::uint32_t dstH,
                                              bool linearLight);

// Cuts x, y, w, h out of every plane in an RGBA8 buffer: planes of srcW x srcH, one after another. The number of planes
// comes from srcBytes alone, so a plane that isn't there is never read. Empty when the rectangle doesn't fit.
std::vector<std::uint8_t> cropRgba8Planes(const std::uint8_t* src, std::size_t srcBytes, std::uint32_t srcW,
                                          std::uint32_t srcH, std::uint32_t x, std::uint32_t y, std::uint32_t w,
                                          std::uint32_t h);

}  // namespace rawrcam::encoding::jpeg
