#pragma once
#include <cstddef>
#include <vector>

namespace rawrcam::session {

// Fine detail of a RAW crop (black taken off, even width and height), independent of its brightness: each 2x2 group is
// one grey pixel, minus the mean of its four neighbours, squared, over the squared mean level. 0 = nothing to measure.
inline double focusDetail(const float* cfa, std::size_t w, std::size_t h, std::vector<float>& grey) {
    const std::size_t gw = w / 2, gh = h / 2;
    if (gw < 3 || gh < 3) return 0.0;
    grey.resize(gw * gh);
    double mean = 0.0;
    for (std::size_t y = 0; y < gh; ++y)
        for (std::size_t x = 0; x < gw; ++x) {
            const float* p = cfa + 2 * y * w + 2 * x;
            const float v = 0.25f * (p[0] + p[1] + p[w] + p[w + 1]);
            grey[y * gw + x] = v;
            mean += v;
        }
    mean /= double(gw * gh);
    if (!(mean > 1.0)) return 0.0;
    double sum = 0.0;
    for (std::size_t y = 1; y + 1 < gh; ++y)
        for (std::size_t x = 1; x + 1 < gw; ++x) {
            const float* p = grey.data() + y * gw + x;
            const double d = p[0] - 0.25 * (p[-1] + p[1] + p[-std::ptrdiff_t(gw)] + p[gw]);
            sum += d * d;
        }
    return sum / double((gw - 2) * (gh - 2)) / (mean * mean);
}

}  // namespace rawrcam::session
