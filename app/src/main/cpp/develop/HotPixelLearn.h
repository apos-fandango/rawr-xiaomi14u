#pragma once

#include <cstdint>
#include <functional>
#include <string>
#include <vector>

namespace rawrcam::develop {

// What one photo teaches the lens's hot pixel map (HotPixelMemory): its stand-outs ([candidates], from
// findStandoutCandidates) count one sighting each, or, with Settings → RAW → Learned pixels "Learn from the next photo" armed and
// the lens covered, are confirmed at once; the armed flag is used up and the answer written for the app. Returns the
// sites known now. Taken out of the single-photo JPEG (Dec 27, user), so a photo saved as DNG only teaches too: before,
// those never learned anything and an armed Learn waited for good. [emit]: one diagnostic line, may be empty.
std::vector<int32_t> learnHotPixelsFromPhoto(const std::string& filesDir, const std::string& mapKey,
                                             const std::vector<uint8_t>& raw16, uint32_t width, uint32_t height, float black,
                                             float white, const std::vector<int32_t>& candidates,
                                             const std::function<void(const std::string&)>& emit = {});

// A frame of a burst, timed run or Star trails, by its file name: a run on a tripod shows the same lamp on the same
// photosite in every frame, which would teach it as a hot pixel.
bool isRunFrameName(const std::string& displayName) noexcept;

}  // namespace rawrcam::develop
