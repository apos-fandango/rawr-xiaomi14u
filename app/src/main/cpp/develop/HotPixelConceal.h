#pragma once

#include <cstddef>
#include <cstdint>
#include <vector>

#include "develop/HotPixelRule.h"

namespace rawrcam::develop {

// Median-conceals listed hot pixels in a tightly-packed RAW16 image.
// raw16 must be width*height*sizeof(uint16_t) bytes, row-major.
// hotPixelMap is flat [x0,y0,x1,y1,...] in stored-image pixels; out-of-bounds
// points are skipped. Only the JPEG/preview copy is concealed; DNG bytes stay
// untouched (a future FixBadPixels opcode can carry the same list).
// Returns the number of pixels actually replaced.
std::size_t concealHotPixelsInPackedRaw16(std::vector<uint8_t>& raw16, uint32_t width, uint32_t height,
                                          const std::vector<int32_t>& hotPixelMap) noexcept;

// X14U (Dec 21): warm-pixel cluster sites (HotPixelMemory::knownWarm): each takes the median of the same-colour
// photosites on the ring 4 pixels out (16 sites), outside the cluster; the nearer neighbours are part of the same defect.
// Sequential and in place. Returns how many were filled.
std::size_t concealClustersInPackedRaw16(std::vector<uint8_t>& raw16, uint32_t width, uint32_t height,
                                         const std::vector<int32_t>& sites) noexcept;

// Finds defective photosites the camera didn't report (X14U: no hot pixel map on any camera): a pixel far above
// (hot) or below (dead) all 8 same-colour neighbours at distance 2 whose 4 adjacent other-colour pixels don't
// share the peak (a real point of light spreads into them). Returns [x0,y0,...] for concealHotPixelsInPackedRaw16,
// at most maxPoints (none past that: the frame is not a defect pattern).
// [rule] (Dec 27): Settings → RAW → Hot pixel cleanup's strength, for the hot side; dead pixels keep the 1.5 % floor.
std::vector<int32_t> detectHotPixelsInPackedRaw16(const std::vector<uint8_t>& raw16, uint32_t width, uint32_t height,
                                                  float blackLevel, float whiteLevel, const HotPixelRule& rule = {},
                                                  std::size_t maxPoints = 200000) noexcept;

// Dec 10 (ported from Paulo's Rawr 17U fork, findIsolatedHotPixels, after Tom's 1/4 s ISO 800 report): a pixel at least
// 20 10-bit steps over black with every same-colour neighbour (distance 2) and every adjacent pixel under a third of it,
// except one adjacent pixel of another colour that may be lit up to as bright (a defect pair: both are returned).
// On the user's covered-lens 3.2x DNGs it repairs pairs ours misses (leftovers 119 -> 52 with both). [x0, y0, ...].
// [rule] raises the least brightness to its floor (Low); the third of the peak stays.
std::vector<int32_t> findPairedHotPixels(const std::vector<uint8_t>& raw16, uint32_t width, uint32_t height, float black,
                                         float white, const HotPixelRule& rule = {}) noexcept;

// Dec 10: candidates for the learned map (HotPixelMemory): a pixel over the median of its 8 same-colour neighbours by
// more than max(10 robust sigmas of that difference, 2% of the range), with every adjacent pixel of another colour
// under half of it (a real light, however small, spreads into them through the lens). Looser than the finders above,
// so one frame proves nothing; the same site in two different photos does. Empty when more than maxPoints stand out
// (a textured or very noisy frame: nothing to learn from it).
std::vector<int32_t> findStandoutCandidates(const std::vector<uint8_t>& raw16, uint32_t width, uint32_t height,
                                            float black, float white, std::size_t maxPoints = 60000) noexcept;

}  // namespace rawrcam::develop
