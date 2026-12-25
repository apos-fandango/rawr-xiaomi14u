#pragma once
#include <sys/system_properties.h>

#include <cstdint>
#include <fstream>
#include <string>

// X14U (Dec 25, user: merges feel slow to save): whether the merge memory (the 12 MP arena, ~750 MB, and the still
// engines, ~310 MB) stays ready between photos.
namespace rawrcam::capture::multiframe {

// Kept while the phone has this much free besides it.
inline constexpr std::uint64_t kMergeMemoryKeepFreeBytes = 3584ull * 1024u * 1024u;
// The largest frame whose memory is kept (12.5 MP; a 50 MP merge needs several GB of its own).
inline constexpr std::uint64_t kKeptMergePixels = 13'000'000;

// /proc MemAvailable; 0 when unreadable (callers log it, never gate on 0).
inline std::uint64_t readMemAvailableBytes() {
    std::ifstream in("/proc/meminfo");
    std::string key, unit;
    std::uint64_t kb = 0;
    while (in >> key >> kb >> unit)
        if (key == "MemAvailable:") return kb * 1024u;
    return 0;
}

// debug.rawr.mf_warm_arena: 0 = laid out at the shutter and freed a minute after the last merge (as on Dec 23),
// 1 = laid out at the start whatever is free, unset (-1) = by what is free.
inline int mergeMemoryChoice() noexcept {
    char prop[PROP_VALUE_MAX] = {};
    if (__system_property_get("debug.rawr.mf_warm_arena", prop) <= 0) return -1;
    return prop[0] == '0' ? 0 : prop[0] == '1' ? 1 : -1;
}

}  // namespace rawrcam::capture::multiframe
