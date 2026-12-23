#pragma once

#if defined(__ANDROID__)
#include <sys/system_properties.h>
#endif

namespace rawrcam::pipeline {

/**
 * X14U (Dec 23, user: the phone slows while Rawr is open): the multiframe ring is filled straight from the camera
 * buffer, so the three owned 25 MB "bridge" copies are neither allocated nor written on every frame (the video takes
 * showed the copy alone cost ~2.5 ms of GPU a frame). `adb shell setprop debug.rawr.ring_direct 0` (then reopen the
 * app) restores the bridge copy. Read once per process.
 */
inline bool ringDirectEnabled() {
    static const bool enabled = [] {
#if defined(__ANDROID__)
        char value[PROP_VALUE_MAX] = {};
        return !(__system_property_get("debug.rawr.ring_direct", value) > 0 && value[0] == '0');
#else
        return true;
#endif
    }();
    return enabled;
}

}  // namespace rawrcam::pipeline
