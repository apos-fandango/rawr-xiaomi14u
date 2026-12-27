#pragma once
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <optional>
#include <string>
#include <vector>

#include "camera/CameraRouting.h"

// X14U: no flash when a camera session starts (lens switch, Dec 23; Photo to Video and back, every other start, Dec 27).
// The camera's own AE hands over to rawr AE about 0.4 s into a session. The new shutter then reaches the picture before
// the new ISO does (1/100 ISO 1484 to 1/30 ISO 447: 130 ms about 1.7 stops too bright). So
//  - a session starts on rawr AE's last exposure where that still fits (canCarryExposure, seedRawrAe), or
//  - rawr AE first takes the camera's own exposure over unchanged, and moves from there (takeoverPair).
namespace rawrcam::camera {

/** How long rawr AE's last exposure stays a good start: only while the camera restarts under the user's hands (another
 * lens, Photo to Video). After any break the light may be another one: starts carried over up to 5.5 stops off in the
 * logs, while the camera's own AE had measured the light by its first frame. Coming back to the app never carries over. */
inline constexpr std::int64_t kCarryExposureMs = 3'000;
/** The camera's own exposure is kept this long after its AE is switched off. */
inline constexpr std::int64_t kTakeoverHoldMs = 250;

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

/** Another lens (its ISO is its own, by the standard), or the same one counting ISO the same. */
[[nodiscard]] inline bool canCarryExposure(const LensRoute& from, const LensRoute& to) {
    return from.cameraId != to.cameraId || from.physicalCameraId != to.physicalCameraId || sameIsoScale(from, to);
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

/** The pair for the camera's running exposure ([iso] as reported, [reportedPerRequest] 0 = unknown) with its AE off;
 * nullopt when the limits can't hold it: then a jump can't be avoided. */
[[nodiscard]] inline std::optional<RawrAePair> takeoverPair(std::int64_t shutterNs, std::int32_t iso,
                                                            double reportedPerRequest, const RawrAeSeedLimits& limits) {
    if (shutterNs <= 0 || iso <= 0) return std::nullopt;
    const double wantIso = double(iso) / (reportedPerRequest > 0.0 ? reportedPerRequest : 1.0);
    RawrAePair out;
    out.shutterNs = std::clamp(shutterNs, std::max<std::int64_t>(1, limits.shutterMinNs),
                               std::max(std::max<std::int64_t>(1, limits.shutterMinNs), limits.shutterMaxNs));
    out.iso = std::int32_t(std::clamp<double>(double(std::llround(wantIso)), std::max(1, limits.isoMin),
                                              std::max(std::max(1, limits.isoMin), limits.isoMax)));
    const double change = std::log2(double(out.shutterNs) * out.iso) - std::log2(double(shutterNs) * wantIso);
    if (std::abs(change) > 0.15) return std::nullopt;
    return out;
}
}  // namespace rawrcam::camera
