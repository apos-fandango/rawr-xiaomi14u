// The digital zoom's enlarging (Lanczos-3 in linear light) against a plain two-pass version written out here.
#include "encoding/jpeg/ImageResample.h"

#undef NDEBUG
#include <algorithm>
#include <cassert>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <random>
#include <vector>

namespace {
constexpr double kPi = 3.14159265358979323846;
double lanczos(double x) {
    x = std::abs(x);
    if (x < 1e-8) return 1.0;
    if (x >= 3.0) return 0.0;
    return 3.0 * std::sin(kPi * x) * std::sin(kPi * x / 3.0) / (kPi * kPi * x * x);
}
// One axis: out[i] = sum of weights * in[j], edges cut and renormalized.
std::vector<double> axis(const std::vector<double>& in, int n, int lines, int m, bool rows) {
    std::vector<double> out(std::size_t(m) * lines);
    const double scale = double(n) / m, wide = std::max(1.0, scale);
    for (int i = 0; i < m; ++i) {
        const double centre = (i + 0.5) * scale - 0.5;
        const int lo = std::max(0, int(std::floor(centre - 3.0 * wide)) + 1), hi = std::min(n - 1, int(std::floor(centre + 3.0 * wide)));
        double sum = 0.0;
        for (int j = lo; j <= hi; ++j) sum += lanczos((j - centre) / wide);
        for (int l = 0; l < lines; ++l) {
            double v = 0.0;
            for (int j = lo; j <= hi; ++j) v += lanczos((j - centre) / wide) / sum * (rows ? in[std::size_t(l) * n + j] : in[std::size_t(j) * lines + l]);
            (rows ? out[std::size_t(l) * m + i] : out[std::size_t(i) * lines + l]) = v;
        }
    }
    return out;
}
double decode(double c) { return c <= 0.04045 ? c / 12.92 : std::pow((c + 0.055) / 1.055, 2.4); }
double encode(double l) { return l <= 0.0031308 ? l * 12.92 : 1.055 * std::pow(l, 1.0 / 2.4) - 0.055; }

void check(int w, int h, int dw, int dh, bool linear) {
    const std::size_t pitch = std::size_t(w) * 4 + 8;
    std::vector<std::uint8_t> src(pitch * h);
    std::mt19937 g(unsigned(w * 31 + dw));
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x)
            for (int c = 0; c < 4; ++c)
                src[y * pitch + std::size_t(x) * 4 + c] = std::uint8_t((x / 9 + y / 7) % 3 == 0 ? g() & 255 : (x * 3 + y * 2 + c * 40) & 255);
    const auto out = rawrcam::encoding::jpeg::resizeRgba8Lanczos3(src.data(), w, h, pitch, dw, dh, linear);
    assert(out.size() == std::size_t(dw) * dh * 4);
    int worst = 0;
    for (int c = 0; c < 3; ++c) {
        std::vector<double> in(std::size_t(w) * h);
        for (int y = 0; y < h; ++y)
            for (int x = 0; x < w; ++x) {
                const double v = src[y * pitch + std::size_t(x) * 4 + c] / 255.0;
                in[std::size_t(y) * w + x] = linear ? decode(v) : v;
            }
        const auto expected = axis(axis(in, w, h, dw, true), h, dw, dh, false);
        for (std::size_t i = 0; i < expected.size(); ++i) {
            // As the code: 4096 steps of linear light, then the sRGB byte.
            const double l = std::floor(std::clamp(expected[i], 0.0, 1.0) * 4096.0 + 0.5) / 4096.0;
            const int want = int(std::lround((linear ? encode(l) : l) * 255.0));
            // Rounding may land one linear step away: a byte or two in the deepest shadows.
            const int slack = linear && want < 40 ? 4 : 1;
            const int off = std::abs(want - int(out[i * 4 + c]));
            worst = std::max(worst, off);
            assert(off <= slack);
        }
    }
    for (std::size_t i = 3; i < out.size(); i += 4) assert(out[i] == 255);
    std::printf("%dx%d -> %dx%d linear=%d worst %d\n", w, h, dw, dh, linear ? 1 : 0, worst);
}
}  // namespace

// The gain map's cut (Dec 27): a map fitted on the GPU is one plane, an unfitted one two (gains, then colour). Each buffer
// is exactly its own size, so a read past its end shows under the address sanitizer.
void checkPlanes() {
    using rawrcam::encoding::jpeg::cropRgba8Planes;
    constexpr std::uint32_t w = 40, h = 30, x = 6, y = 4, cw = 26, ch = 20;
    for (const std::size_t planes : {1, 2}) {
        std::vector<std::uint8_t> src(planes * w * h * 4u);
        for (std::size_t i = 0; i < src.size(); ++i) src[i] = std::uint8_t(i * 31u + i / 251u);
        const auto out = cropRgba8Planes(src.data(), src.size(), w, h, x, y, cw, ch);
        assert(out.size() == planes * cw * ch * 4u);
        for (std::size_t p = 0; p < planes; ++p)
            for (std::uint32_t r = 0; r < ch; ++r)
                for (std::uint32_t c = 0; c < cw * 4u; ++c)
                    assert(out[(p * ch + r) * cw * 4u + c] == src[((p * h + y + r) * w + x) * 4u + c]);
        assert(cropRgba8Planes(src.data(), src.size(), w, h, 20, 4, cw, ch).empty());
    }
    assert(cropRgba8Planes(nullptr, 0, w, h, x, y, cw, ch).empty());
}

int main() {
    checkPlanes();
    for (const bool linear : {true, false}) {
        check(1, 1, 5, 7, linear);
        check(3, 2, 90, 70, linear);
        check(120, 90, 120, 90, linear);
        check(161, 121, 245, 184, linear);  // about 1.5x zoom
        check(245, 184, 161, 121, linear);
        check(300, 40, 77, 200, linear);
    }
    assert(rawrcam::encoding::jpeg::resizeRgba8Lanczos3(nullptr, 1, 1, 4, 2, 2, true).empty());
    std::puts("image_resample_test ok");
    return 0;
}
