#pragma once

#include <string>
#include <vector>

#include "camera/CameraProfileJson.h"
#include "camera/CameraRouting.h"
#include "geometry/RawGeometry.h"

namespace rawrcam::camera {

// X14U (Dec 27, user: Ed's Rawr goes from Photo to Video at once, ours stood still for 0.9 s): what a running camera
// session takes over from another route of the same lens without a restart: the values of per-request keys, the colour
// profile (.dcp) and the exposure limits. Everything else (camera, streams, session keys, levels, companion) must be the
// same. The RAW size may be written differently (0x0 = the largest) as long as it comes out as the stream that runs.
[[nodiscard]] inline bool runsOnSession(const LensRoute& before, const LensRoute& after,
                                        const geometry::RawStreamOption& running,
                                        const std::vector<geometry::RawStreamOption>& available) {
    if (!(before.preferredStream.format == after.preferredStream.format &&
          before.preferredStream.width == after.preferredStream.width &&
          before.preferredStream.height == after.preferredStream.height)) {
        if (before.highResLive || after.highResLive) return false;
        const auto wanted = geometry::negotiateRawStream(available, after.preferredStream);
        if (!wanted || wanted->format != running.format || wanted->width != running.width ||
            wanted->height != running.height)
            return false;
    }
    const auto rest = [](LensRoute r) {
        for (auto& k : r.vendorKeys)
            if (k.scope == CameraKeySetting::Scope::Request) k.values.clear();
        r.preferredStream = {};
        r.exposure = {};
        r.dcpPath.clear();
        r.dcp = nullptr;
        r.dcpError.clear();
        return serializeCameraProfile({"", {r}});
    };
    return rest(before) == rest(after);
}

}  // namespace rawrcam::camera
