#pragma once
#include <cstdint>

namespace rawrcam::session {
// X14U digital zoom across a lens switch: a crop set after the switch began is for the new lens, so the frames of the
// camera it leaves (camera generation leaving_) keep the crop they had.
class LensSwitchZoom {
   public:
    /** A lens was picked while camera [current] is the last one set up; 0 = none yet, so no old frames to keep. The
     * app picks the saved lens at start, before any camera: holding "camera 1" there froze the zoom of the first
     * camera until another lens was chosen (user, Dec 27). */
    void begin(std::uint64_t current) noexcept { leaving_ = current; }
    void cancel() noexcept { leaving_ = 0; }
    /** The camera generation whose frames keep their crop (0 = none), with camera [current] set up. */
    std::uint64_t holdThrough(std::uint64_t current) noexcept {
        if (current > leaving_) leaving_ = 0;
        return leaving_;
    }

   private:
    std::uint64_t leaving_ = 0;
};
}  // namespace rawrcam::session
