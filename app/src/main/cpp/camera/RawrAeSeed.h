#pragma once
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <string>
#include <vector>

#include "camera/CameraRouting.h"

// X14U: a new session starts on rawr AE's last exposure instead of the camera's own AE, whose hand-over to rawr AE
// half a second later shows as a flash (lens switch, Dec 23; Photo to Video and back, Dec 27).
namespace rawrcam::camera {

/** Do two routes of one camera count ISO the same? The same sensor-mode keys and operating mode do, whatever the stream
 * (Photo's 4:3 RAW10 against the video lens's 16:9 RAW16 on the 1x), the limits or the aperture; DCG against no DCG or
 * 50 MP against 12 MP may not. */
[[nodiscard]] inline bool sameIsoScale(const LensRoute& a, const LensRoute& b) {
    if (a.cameraId != b.cameraId || a.physicalCameraId != b.physicalCameraId || a.opMode != b.opMode) return false;
    const auto modeKeys = [](const LensRoute& r) {
        std::vector<const CameraKeySetting*> keys;
        for (const auto& k : r.vendorKeys)
            if (k.enabled && k.tag.rfind("com.xiaomi.lens.aperture", 0) != 0) keys.push_back(&k);
        return keys;
    };
    const auto x = modeKeys(a), y = modeKeys(b);
    if (x.size() != y.size()) return false;
    return std::all_of(x.begin(), x.end(), [&](const CameraKeySetting* k) {
        return std::any_of(y.begin(), y.end(), [&](const CameraKeySetting* o) {
            return o->tag == k->tag && o->scope == k->scope && o->values == k->values;
        });
    });
}

struct RawrAePair {
    std::int64_t shutterNs = 0;
    std::int32_t iso = 0;
};
struct RawrAeSeedLimits {
    std::int32_t isoMin = 1, isoMax = 1;
    std::int64_t shutterMinNs = 1, shutterMaxNs = 1;  // the viewfinder's longest; in video the frame time
};

/** The last pair for the new session: [apertureRatio] = (new f / old f)^2, [gainEv] the digital gain it ran with. ISO
 * takes the difference, the shutter is never longer than it was, and what a shorter limit takes goes to the ISO. */
[[nodiscard]] inline RawrAePair seedRawrAe(const RawrAePair& last, double apertureRatio, double gainEv,
                                           const RawrAeSeedLimits& limits) {
    const std::int64_t shutterMin = std::max<std::int64_t>(1, limits.shutterMinNs);
    const std::int64_t longest = std::max(shutterMin, std::min(last.shutterNs, limits.shutterMaxNs));
    const double wantIso =
        double(last.iso) * apertureRatio * std::exp2(gainEv) * (double(last.shutterNs) / double(longest));
    const std::int32_t isoLow = std::max(1, limits.isoMin);
    RawrAePair out;
    out.iso = std::int32_t(
        std::clamp<double>(double(std::llround(wantIso)), isoLow, std::max(isoLow, limits.isoMax)));
    out.shutterNs = std::clamp<std::int64_t>(std::int64_t(double(longest) * (wantIso / double(out.iso))), shutterMin,
                                             longest);
    return out;
}
}  // namespace rawrcam::camera
