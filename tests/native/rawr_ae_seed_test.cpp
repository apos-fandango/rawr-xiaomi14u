// X14U: the exposure a new session starts on (lens switch, Photo to Video and back).
#include "camera/RawrAeSeed.h"

#undef NDEBUG
#include <cassert>
#include <cmath>
#include <cstdio>

using namespace rawrcam::camera;
namespace {
CameraKeySetting key(const char* tag, double value) {
    CameraKeySetting k;
    k.tag = tag;
    k.scope = CameraKeySetting::Scope::Request;
    k.values = {value};
    return k;
}
LensRoute mainCamera(double aperture) {
    LensRoute r;
    r.lensId = "1x";
    r.cameraId = "0";
    r.physicalCameraId = "2";
    r.vendorKeys = {key("com.xiaomi.lens.aperture", aperture), key("com.xiaomi.lens.apertureMode", 1),
                    key("xiaomi.app.module", 167)};
    return r;
}
double ev(const RawrAePair& p) { return std::log2(double(p.shutterNs) * p.iso); }
}  // namespace

int main() {
    const char* kMode = "org.codeaurora.qcamera3.sensor_meta_data.current_mode";
    // Photo and the video lens of the 1x: other stream, limits and aperture, the same ISO.
    const LensRoute photo = mainCamera(1.63);
    LensRoute video = mainCamera(4.0);
    video.exposure.shutterMaxNs = 0;
    video.preferredStream.width = 4096;
    video.preferredStream.height = 2304;
    assert(sameIsoScale(photo, video) && sameIsoScale(video, photo));
    // DCG on one side only: not the same; on both: the same.
    LensRoute photoDcg = photo, videoDcg = video;
    photoDcg.vendorKeys.push_back(key(kMode, 7));
    assert(!sameIsoScale(photoDcg, video) && !sameIsoScale(video, photoDcg));
    videoDcg.vendorKeys.insert(videoDcg.vendorKeys.begin(), key(kMode, 7));
    assert(sameIsoScale(photoDcg, videoDcg));
    // A switched-off key doesn't count; 50 MP's operating mode does.
    LensRoute off = photoDcg;
    off.vendorKeys.back().enabled = false;
    assert(sameIsoScale(off, video));
    LensRoute fullSize = photo;
    fullSize.opMode = 33011;
    assert(!sameIsoScale(photo, fullSize));

    // The exposure carries over to another lens, also 0.5x <-> 1x (one camera, two sensors); not to DCG on the same.
    LensRoute wide = photoDcg;
    wide.physicalCameraId = "3";
    assert(!sameIsoScale(photo, wide) && canCarryExposure(photo, wide) && canCarryExposure(photo, video));
    assert(!canCarryExposure(photoDcg, photo) && !canCarryExposure(photo, fullSize));

    const RawrAeSeedLimits stills{50, 3200, 36'044, 200'000'000};
    const RawrAePair last{30'000'000, 410};
    // Nothing changes: the same pair.
    auto p = seedRawrAe(last, 1.0, 0.0, stills);
    assert(p.iso == 410 && p.shutterNs == last.shutterNs);
    // Video at 60 fps: the shutter fits the frame, the ISO makes up for it.
    p = seedRawrAe(last, 1.0, 0.0, {50, 3200, 36'044, 16'666'666});
    assert(p.shutterNs <= 16'666'666 && std::abs(ev(p) - ev(last)) < 0.02);
    // 30 fps keeps 30 ms.
    p = seedRawrAe(last, 1.0, 0.0, {50, 3200, 36'044, 33'333'333});
    assert(p.shutterNs == 30'000'000 && p.iso == 410);
    // Smaller aperture: more ISO; ISO at its lower end: a shorter shutter, never a longer one.
    p = seedRawrAe({30'000'000, 226}, (1.8 / 1.63) * (1.8 / 1.63), 0.0, stills);
    assert(p.iso == 276 && p.shutterNs <= 30'000'000 && p.shutterNs > 29'900'000);
    p = seedRawrAe({30'000'000, 60}, 0.5, 0.0, stills);
    assert(p.iso == 50 && p.shutterNs == 18'000'000);
    // Past the top ISO the shutter stays.
    p = seedRawrAe({30'000'000, 3000}, 1.0, 1.0, stills);
    assert(p.iso == 3200 && p.shutterNs == 30'000'000);

    // Taking over from the camera's AE: exactly its exposure, the ISO in the request's count.
    auto t = takeoverPair(10'000'000, 1484, 0.0, stills);
    assert(t && t->shutterNs == 10'000'000 && t->iso == 1484);
    t = takeoverPair(10'000'000, 800, 0.25, stills);
    assert(t && t->iso == 3200);
    // Past the limits: no exact hand-over; nothing measured yet: none either.
    assert(!takeoverPair(10'000'000, 6400, 0.0, stills));
    assert(!takeoverPair(50'000'000, 400, 0.0, {50, 3200, 36'044, 16'666'666}));
    assert(!takeoverPair(0, 400, 0.0, stills) && !takeoverPair(10'000'000, 0, 0.0, stills));
    std::puts("rawr_ae_seed_test ok");
}
