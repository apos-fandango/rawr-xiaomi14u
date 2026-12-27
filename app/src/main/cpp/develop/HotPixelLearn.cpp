#include "develop/HotPixelLearn.h"

#include <unistd.h>

#include <algorithm>
#include <cstddef>
#include <cstdio>
#include <utility>

#include "develop/HotPixelMemory.h"

namespace rawrcam::develop {

std::vector<int32_t> learnHotPixelsFromPhoto(const std::string& filesDir, const std::string& mapKey,
                                             const std::vector<uint8_t>& raw16, uint32_t width, uint32_t height, float black,
                                             float white, const std::vector<int32_t>& candidates,
                                             const std::function<void(const std::string&)>& emit) {
    // Dec 11, Settings → RAW → Learned pixels "Learn from the next photo": a covered-lens photo counts its stand-outs as
    // confirmed at once. Only a dark frame (mean under 2% of the range above black); a lit one is refused, so
    // stars and lamps are never taught.
    int weight = 1;
    // Dec 12 (user: the 1x learned 16101 pixels from one teach): a teach keeps only clearly bright stand-outs,
    // at least 2.5% of the range above black (a dot that shows in a normal photo), the brightest 4000 per 12 MP at most.
    // Faint warm pixels that never show were being taught too.
    std::vector<int32_t> teachSites;
    const std::string teachFlag = HotPixelMemory::teachFlagPath(filesDir);
    if (!filesDir.empty() && ::access(teachFlag.c_str(), F_OK) == 0) {
        std::remove(teachFlag.c_str());
        const auto* px = reinterpret_cast<const uint16_t*>(raw16.data());
        const std::size_t n = std::size_t(width) * height;
        double sum = 0.0;
        std::size_t count = 0;
        for (std::size_t i = 0; i < n; i += 97) {
            sum += std::max(0.0, double(px[i]) - black);
            ++count;
        }
        const double mean = count ? sum / double(count) : 0.0;
        const bool dark = mean < 0.02 * std::max(1.0, double(white) - black);
        if (dark) {
            weight = 2;
            const double floorDn = 0.025 * std::max(1.0, double(white) - black);
            std::vector<std::pair<double, std::size_t>> bright;
            for (std::size_t c = 0; c + 1 < candidates.size(); c += 2) {
                const std::size_t at = std::size_t(candidates[c + 1]) * width + std::size_t(candidates[c]);
                const double v = double(px[at]) - black;
                if (v >= floorDn) bright.emplace_back(v, c);
            }
            std::sort(bright.begin(), bright.end(), [](const auto& a, const auto& b) { return a.first > b.first; });
            // Dec 15 (user's 3x 50 MP teach: 9487 stand-outs, 4000 taught, dots left): the cap scales with the
            // frame, 4000 per 12 MP (16000 at 50 MP).
            const std::size_t cap = std::max<std::size_t>(
                4000, std::size_t(4000.0 * double(width) * height / (4096.0 * 3072.0) + 0.5));
            if (bright.size() > cap) bright.resize(cap);
            for (const auto& [v, c] : bright) {
                teachSites.push_back(candidates[c]);
                teachSites.push_back(candidates[c + 1]);
            }
        }
        if (FILE* f = std::fopen(HotPixelMemory::teachResultPath(filesDir).c_str(), "w")) {
            std::fprintf(f, "%s %s %zu\n", dark ? "ok" : "bright", mapKey.c_str(),
                         dark ? teachSites.size() / 2 : std::size_t(0));
            std::fclose(f);
        }
        if (emit)
            emit(std::string("HOT_PIXEL_TEACH ") + (dark ? "ok" : "bright") + " lens=" + mapKey +
             " candidates=" + std::to_string(candidates.size() / 2) + " taught=" + std::to_string(teachSites.size() / 2) +
             " mean=" + std::to_string(mean));
    }
    return HotPixelMemory::learn(filesDir, mapKey, width, height, weight > 1 ? teachSites : candidates, 2, weight);
}

bool isRunFrameName(const std::string& displayName) noexcept {
    for (const char* run : {"BURST_", "TIMED_", "TRAILS_"})
        if (displayName.find(run) != std::string::npos) return true;
    return false;
}

}  // namespace rawrcam::develop
