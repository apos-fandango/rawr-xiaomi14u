#pragma once

#include <cmath>
#include <cstdint>

namespace rawrcam::video {

// From Paulo Gonçalves' Rawr 17U: where a recording's file begins. In the first take after opening the app the camera skips frames in the
// first half second (17U, 60 fps, Dec 26: 8 frames between 0.1 and 0.45 s, none of them lost by the app). The encoded
// frames are held in memory meanwhile; a start with no gap is written whole, one with gaps begins at the first key frame
// after the camera is steady again (asked of the encoder). Pure: the caller holds the frames.
class VideoStartGate {
   public:
    static constexpr int64_t kCleanUs = 500'000;     // no gap for this long: write everything
    static constexpr int64_t kSteadyUs = 100'000;    // after the last gap, before a key frame is asked for
    static constexpr int64_t kGiveUpUs = 1'200'000;  // never held longer: write everything, gaps and all

    enum class Step {
        Hold,         // keep this frame too
        AskKeyFrame,  // keep it, and ask the encoder for a key frame
        WriteAll,     // write every held frame, this one last
        WriteFromThis // drop the held frames; the file begins with this one
    };

    explicit VideoStartGate(int fps) noexcept : fps_(fps > 0 ? fps : 30) {}

    // Frames in the encoder's output order. B frames (a time that goes back) end the wait at once.
    Step add(int64_t ptsUs, bool keyFrame) noexcept {
        if (firstUs_ < 0) {
            firstUs_ = lastUs_ = ptsUs;
            return Step::Hold;
        }
        if (ptsUs <= lastUs_) return Step::WriteAll;
        const int64_t missed = std::llround(double(ptsUs - lastUs_) * fps_ / 1'000'000.0) - 1;
        lastUs_ = ptsUs;
        if (missed > 0) {
            missed_ += missed;
            gapEndUs_ = ptsUs;
            asked_ = false;
        }
        if (gapEndUs_ < 0) return ptsUs - firstUs_ >= kCleanUs ? Step::WriteAll : Step::Hold;
        const bool steady = ptsUs - gapEndUs_ >= kSteadyUs;
        if (keyFrame && steady) return Step::WriteFromThis;
        if (ptsUs - firstUs_ >= kGiveUpUs) return Step::WriteAll;
        if (steady && !asked_) {
            asked_ = true;
            return Step::AskKeyFrame;
        }
        return Step::Hold;
    }

    int64_t missedFrames() const noexcept { return missed_; }
    int64_t firstUs() const noexcept { return firstUs_; }

   private:
    int fps_;
    int64_t firstUs_ = -1, lastUs_ = -1, gapEndUs_ = -1, missed_ = 0;
    bool asked_ = false;
};

}  // namespace rawrcam::video
