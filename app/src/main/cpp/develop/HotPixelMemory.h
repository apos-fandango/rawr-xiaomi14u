#pragma once
// Dec 10: hot pixels learned per camera and RAW size, for single photos. The idea and the file per camera and size are
// Paulo Gonçalves's (utalpt/rawr, xiaomi-17u, HotPixelMemory, fd226784), after Tom's report of coloured dots at 1/4 s.
// Here the sites are learned from single photos themselves (no burst readback): a site that stands out alone
// (findStandoutCandidates) in two different photos is a sensor defect; a star or a far light doesn't sit on the same
// photosite of two different shots alone. On the user's covered-lens 3.2x set two-thirds of what the single-frame
// finders left at 1/4 s were on the same sites at 1/8 s.
#include <cstdint>
#include <string>
#include <vector>

namespace rawrcam::develop::HotPixelMemory {

// Counts this photo's candidates ([x0, y0, ...]; one sighting per site per call), saves, and returns the sites seen in
// at least [minHits] photos so far ([x0, y0, ...]), this one included. File: <filesDir>/hot_pixels/<lens>_<W>x<H>.bin.
std::vector<std::int32_t> learn(const std::string& filesDir, const std::string& cameraId, std::uint32_t width,
                                std::uint32_t height, const std::vector<std::int32_t>& candidates, int minHits = 2);

}  // namespace rawrcam::develop::HotPixelMemory
