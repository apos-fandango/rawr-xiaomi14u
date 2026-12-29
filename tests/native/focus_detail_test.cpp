#include "session/FocusDetail.h"

#include <cassert>
#include <cmath>
#include <vector>

namespace {
// Stripes 8 pixels wide with an edge blurred over [blur] pixels, at a brightness.
std::vector<float> stripes(int w, int h, float blur, float light) {
    std::vector<float> out(std::size_t(w) * std::size_t(h));
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x) {
            const float phase = std::sin(float(x) * 3.14159265f / 8.0f);
            out[std::size_t(y) * std::size_t(w) + std::size_t(x)] = light * (1.0f + 0.5f * std::tanh(phase * 8.0f / blur));
        }
    return out;
}
}  // namespace

int main() {
    using rawrcam::session::focusDetail;
    std::vector<float> grey;
    const double sharp = focusDetail(stripes(128, 128, 1.0f, 200.0f).data(), 128, 128, grey);
    const double soft = focusDetail(stripes(128, 128, 6.0f, 200.0f).data(), 128, 128, grey);
    const double softer = focusDetail(stripes(128, 128, 20.0f, 200.0f).data(), 128, 128, grey);
    assert(sharp > soft && soft > softer && softer > 0.0);
    // The same scene twice as bright reads the same.
    const double bright = focusDetail(stripes(128, 128, 1.0f, 400.0f).data(), 128, 128, grey);
    assert(std::fabs(bright / sharp - 1.0) < 1e-4);
    // Nothing to measure.
    assert(focusDetail(std::vector<float>(128 * 128, 0.0f).data(), 128, 128, grey) == 0.0);
    assert(focusDetail(std::vector<float>(16, 5.0f).data(), 4, 4, grey) == 0.0);
    return 0;
}
