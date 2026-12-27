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
// [weight] sightings per candidate: 1 for a normal photo; a covered-lens teach (Dec 11) counts [minHits] at once.
std::vector<std::int32_t> learn(const std::string& filesDir, const std::string& cameraId, std::uint32_t width,
                                std::uint32_t height, const std::vector<std::int32_t>& candidates, int minHits = 2,
                                int weight = 1);

// Dec 11: the files dir for [known] (set once by the session at start).
void setFilesDir(const std::string& filesDir);
std::string filesDir();

// The sites learned so far for this camera and size (seen in at least [minHits] photos), without counting anything:
// the DNG writer fixes them in the RAW data. Empty before setFilesDir or with no map.
std::vector<std::int32_t> known(const std::string& cameraId, std::uint32_t width, std::uint32_t height,
                                int minHits = 2);

// X14U (Dec 21, user: merges came out clean of warm pixels, single photos still had them): the warm-pixel clusters a
// merge finds on its burst's mean (rx_hot_mean.comp: on the 50 MP remosaic each defect is a cross of 2-5 same-colour
// photosites, which no single-photo rule finds) are counted per lens and RAW size in their own file
// (<lens>_<W>x<H>.warm, same format), one sighting per merge. Sites seen in [minHits] merges are hidden in single
// photos and their DNGs (filled from the same-colour ring 4 pixels out: concealClustersInPackedRaw16) and in later
// merges, also where that burst's mean misses them. Settings → RAW → Learned pixels shows and forgets them with the lens's map.
void learnWarm(const std::string& cameraId, std::uint32_t width, std::uint32_t height,
               const std::vector<std::int32_t>& sites);
std::vector<std::int32_t> knownWarm(const std::string& cameraId, std::uint32_t width, std::uint32_t height,
                                    int minHits = 2);

// Dec 11, Settings → RAW → Learned pixels "Learn from the next photo": the flag file the app writes, and the result it reads.
std::string teachFlagPath(const std::string& filesDir);
bool teachArmed(const std::string& filesDir);
std::string teachResultPath(const std::string& filesDir);

}  // namespace rawrcam::develop::HotPixelMemory
