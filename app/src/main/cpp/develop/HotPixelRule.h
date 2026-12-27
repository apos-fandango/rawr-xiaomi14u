#pragma once

#include <algorithm>
#include <atomic>

namespace rawrcam::develop {

// Settings → RAW → Hot pixel cleanup (Dec 27, user; a switch and a strength as in a mod Adam Muhammad posted, which had
// two sliders). The strength is how hard one photo is searched for hot pixels nobody has learned yet: a photosite over
// [ratio] times every neighbour plus [floor] of the signal range. Used by the single-photo JPEG and by each frame of a
// merge; learned pixels are fixed at every strength. Off: the RAW stays as captured, learned pixels too.
//
// Two of the user's Dec 17 Star trails frames, 31 min apart (found in one, still there in the other = really hot; the
// learned ones were already fixed in both): Low 60 / 21, Medium 489 / 36, High 2596 / 90. The rest are stars and noise,
// so High is for dark frames without stars. Medium is the rule from before the setting.
struct HotPixelRule {
    bool on = true;
    float floor = 0.015f;
    float ratio = 2.0f;
};

inline constexpr int kHotPixelLevels = 4;  // 0 off, 1 low, 2 medium, 3 high
inline std::atomic<int> gHotPixelLevel{2};  // process-wide, as the app set it last

inline HotPixelRule hotPixelRuleOf(int level) noexcept {
    switch (std::clamp(level, 0, kHotPixelLevels - 1)) {
        case 0: return {false, 0.015f, 2.0f};
        case 1: return {true, 0.030f, 3.0f};
        case 3: return {true, 0.008f, 1.6f};
        default: return {};
    }
}
inline HotPixelRule hotPixelRule() noexcept { return hotPixelRuleOf(gHotPixelLevel.load(std::memory_order_relaxed)); }

}  // namespace rawrcam::develop
