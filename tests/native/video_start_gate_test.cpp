#include <cassert>
#include <cstdio>
#include <vector>

#include "video/VideoStartGate.h"

using rawrcam::video::VideoStartGate;
using Step = VideoStartGate::Step;

namespace {
struct Result {
    Step end = Step::Hold;
    int64_t frame = -1, askedAt = -1;
};
// Frame numbers on the camera's grid; a key frame comes [keyDelay] frames after it is asked for.
Result run(int fps, const std::vector<int64_t>& frames, int keyDelay, int gop = 0) {
    VideoStartGate gate(fps);
    Result out;
    for (size_t i = 0; i < frames.size(); ++i) {
        const bool key = i == 0 || (gop > 0 && frames[i] % gop == 0) ||
                         (out.askedAt >= 0 && frames[i] >= out.askedAt + keyDelay);
        const Step step = gate.add(frames[i] * 1'000'000 / fps, key);
        if (step == Step::AskKeyFrame) out.askedAt = frames[i];
        if (step == Step::WriteAll || step == Step::WriteFromThis) {
            out.end = step;
            out.frame = frames[i];
            return out;
        }
    }
    return out;
}
std::vector<int64_t> grid(int64_t count, const std::vector<int64_t>& missing = {}) {
    std::vector<int64_t> out;
    for (int64_t i = 0; i < count; ++i) {
        bool gone = false;
        for (int64_t m : missing) gone = gone || m == i;
        if (!gone) out.push_back(i);
    }
    return out;
}
}  // namespace

int main() {
    // A steady start is written whole after half a second, at every frame rate.
    for (int fps : {24, 25, 30, 50, 60, 120}) {
        const Result r = run(fps, grid(4 * fps), 3);
        assert(r.end == Step::WriteAll && r.askedAt < 0);
        assert(r.frame * 1000 / fps >= 480 && r.frame * 1000 / fps <= 560);
    }
    // The 17U's first take of Dec 26 16:20: 2, 4, 1 and 1 frames missing up to 0.43 s.
    {
        const Result r = run(60, grid(240, {7, 8, 14, 15, 16, 17, 20, 27}), 4);
        assert(r.end == Step::WriteFromThis);
        assert(r.frame > 28 && r.frame <= 40);  // about 0.6 s in, after the last gap
    }
    // One gap at the very start costs little.
    {
        const Result r = run(60, grid(240, {2, 3}), 4);
        assert(r.end == Step::WriteFromThis && r.frame <= 16);
    }
    // All-intra (APV): the first frame once steady, nothing to ask for.
    {
        const Result r = run(30, grid(120, {3}), 4, 1);
        assert(r.end == Step::WriteFromThis && r.askedAt < 0 && r.frame == 7);
    }
    // A camera that never settles, and an encoder that ignores the request: everything is kept.
    {
        std::vector<int64_t> frames;
        for (int64_t i = 0; i < 240; i += 2) frames.push_back(i);
        assert(run(60, frames, 4).end == Step::WriteAll);
        const Result r = run(60, grid(240, {5}), 1000);
        assert(r.end == Step::WriteAll && r.frame == 72);
    }
    // A gap between the request and its key frame starts the wait again.
    {
        const Result r = run(60, grid(240, {5, 14}), 6);
        assert(r.end == Step::WriteFromThis && r.frame >= 21);
    }
    // B frames: out of order in the encoder's output, nothing is dropped.
    {
        VideoStartGate gate(60);
        assert(gate.add(0, true) == Step::Hold);
        assert(gate.add(66'667, false) == Step::Hold);
        assert(gate.add(33'333, false) == Step::WriteAll);
    }
    std::puts("video_start_gate_test OK");
}
