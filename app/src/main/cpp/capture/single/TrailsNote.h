#pragma once
// What a Star trails photo's EXIF description says in place of "Single frame" (idea and wording from Paulo Gonçalves,
// utalpt/rawr xiaomi-17u). ASCII, as EXIF wants.
#include <cstdint>
#include <cstdio>
#include <string>

namespace rawrcam::capture {

// `used` frames in the picture, `leftOut` as smeared; `wallS` from the first frame's start to the last one's end.
inline std::string trailsNote(uint32_t used, uint32_t leftOut, double frameS, double wallS) {
    char count[48], total[32] = "", out[128];
    if (leftOut) std::snprintf(count, sizeof count, "%u of %u", used, used + leftOut);
    else std::snprintf(count, sizeof count, "%u", used);
    if (wallS >= 60.0) std::snprintf(total, sizeof total, ", %.1f min", wallS / 60.0);
    else if (wallS > 0.0) std::snprintf(total, sizeof total, ", %.0f s", wallS);
    std::snprintf(out, sizeof out, "Star trails: %s %s x %.3g s%s", count, used + leftOut == 1 ? "frame" : "frames", frameS, total);
    return out;
}

}  // namespace rawrcam::capture
