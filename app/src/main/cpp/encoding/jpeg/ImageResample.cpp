#include "encoding/jpeg/ImageResample.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <cstring>
#include <thread>

namespace rawrcam::encoding::jpeg {
namespace {

// One pixel's red, green, blue (and a spare) handled together.
using Rgbx = float __attribute__((vector_size(16)));

constexpr double kPi = 3.14159265358979323846;

double lanczos3(double x) {
    x = std::abs(x);
    if (x < 1e-8) return 1.0;
    if (x >= 3.0) return 0.0;
    const double px = kPi * x;
    return 3.0 * std::sin(px) * std::sin(px / 3.0) / (px * px);
}

// Per output position: the first source index and normalized weights.
struct Taps {
    std::vector<int> first;
    std::vector<int> count;
    std::vector<float> weights;  // count[i] entries per output, stride `stride`
    int stride = 0;
};

Taps makeTaps(std::uint32_t srcN, std::uint32_t dstN) {
    Taps t;
    const double scale = double(srcN) / double(dstN);
    // Downscaling widens the filter (anti-aliasing); upscaling keeps radius 3 source pixels.
    const double support = 3.0 * std::max(1.0, scale);
    const double filterScale = std::max(1.0, scale);
    t.stride = int(std::ceil(support * 2.0)) + 2;
    t.first.resize(dstN);
    t.count.resize(dstN);
    t.weights.assign(std::size_t(dstN) * t.stride, 0.0f);
    for (std::uint32_t i = 0; i < dstN; ++i) {
        const double center = (double(i) + 0.5) * scale - 0.5;
        int lo = int(std::floor(center - support)) + 1;
        int hi = int(std::floor(center + support));
        lo = std::max(lo, 0);
        hi = std::min(hi, int(srcN) - 1);
        const int n = std::max(1, std::min(hi - lo + 1, t.stride));
        double sum = 0.0;
        std::array<double, 64> w{};
        for (int k = 0; k < n && k < 64; ++k) {
            w[k] = lanczos3((double(lo + k) - center) / filterScale);
            sum += w[k];
        }
        if (std::abs(sum) < 1e-12) sum = 1.0;
        t.first[i] = lo;
        t.count[i] = n;
        for (int k = 0; k < n && k < 64; ++k) t.weights[std::size_t(i) * t.stride + k] = float(w[k] / sum);
    }
    return t;
}

template <typename Fn>
void parallelRows(std::uint32_t rows, Fn&& fn) {
    const unsigned threads = std::max(1u, std::min(8u, std::thread::hardware_concurrency()));
    if (threads == 1 || rows < 64) {
        fn(0u, rows);
        return;
    }
    std::vector<std::thread> pool;
    const std::uint32_t chunk = (rows + threads - 1) / threads;
    for (unsigned t = 0; t < threads; ++t) {
        const std::uint32_t a = t * chunk, b = std::min(rows, a + chunk);
        if (a >= b) break;
        pool.emplace_back([&, a, b] { fn(a, b); });
    }
    for (auto& th : pool) th.join();
}

}  // namespace

std::vector<std::uint8_t> resizeRgba8Lanczos3(const std::uint8_t* src, std::uint32_t srcW, std::uint32_t srcH,
                                              std::size_t srcPitch, std::uint32_t dstW, std::uint32_t dstH,
                                              bool linearLight) {
    std::vector<std::uint8_t> out;
    if (!src || srcW == 0 || srcH == 0 || dstW == 0 || dstH == 0) return out;
    // sRGB <-> linear tables (decode exact per byte; encode through 4096 linear steps).
    std::array<float, 256> toLinear{};
    for (int i = 0; i < 256; ++i) {
        const double c = i / 255.0;
        toLinear[i] = linearLight ? float(c <= 0.04045 ? c / 12.92 : std::pow((c + 0.055) / 1.055, 2.4)) : float(c);
    }
    std::vector<std::uint8_t> fromLinear(4097);
    for (int i = 0; i <= 4096; ++i) {
        const double l = i / 4096.0;
        const double c = linearLight ? (l <= 0.0031308 ? l * 12.92 : 1.055 * std::pow(l, 1.0 / 2.4) - 0.055) : l;
        fromLinear[i] = std::uint8_t(std::clamp(std::lround(c * 255.0), 0l, 255l));
    }
    const Taps tx = makeTaps(srcW, dstW);
    const Taps ty = makeTaps(srcH, dstH);
    // X14U (Dec 25): row by row. Each output row needs a handful of source rows, so every thread keeps just those, already
    // stretched sideways, and moves down with them. (The whole picture stretched sideways first took 400 MB for a 50 MP
    // photo, and reading it back column by column was most of the time.) Same sums in the same order: same pixels.
    out.resize(std::size_t(dstW) * dstH * 4u);
    const std::size_t samples = std::size_t(dstW) * 4u;
    parallelRows(dstH, [&](std::uint32_t y0, std::uint32_t y1) {
        std::vector<Rgbx> decoded(srcW);
        std::vector<float> rows(std::size_t(ty.stride) * samples), sum(samples);
        std::vector<std::int32_t> step(samples);
        std::vector<int> held(std::size_t(ty.stride), -1);  // the source row in each place of `rows`
        const auto stretched = [&](int source) -> const float* {
            const std::size_t place = std::size_t(source % ty.stride);
            float* line = rows.data() + place * samples;
            if (held[place] == source) return line;
            held[place] = source;
            const std::uint8_t* p = src + std::size_t(source) * srcPitch;
            for (std::uint32_t x = 0; x < srcW; ++x, p += 4) decoded[x] = Rgbx{toLinear[p[0]], toLinear[p[1]], toLinear[p[2]], 0.0f};
            for (std::uint32_t x = 0; x < dstW; ++x) {
                const Rgbx* from = decoded.data() + tx.first[x];
                const float* w = tx.weights.data() + std::size_t(x) * tx.stride;
                Rgbx total{};
                for (int k = 0; k < tx.count[x]; ++k) total += w[k] * from[k];
                std::memcpy(line + std::size_t(x) * 4u, &total, sizeof(total));
            }
            return line;
        };
        for (std::uint32_t y = y0; y < y1; ++y) {
            const float* w = ty.weights.data() + std::size_t(y) * ty.stride;
            std::fill(sum.begin(), sum.end(), 0.0f);
            float* __restrict total = sum.data();
            for (int k = 0; k < ty.count[y]; ++k) {
                const float* __restrict line = stretched(ty.first[y] + k);
                const float weight = w[k];
                for (std::size_t i = 0; i < samples; ++i) total[i] += weight * line[i];
            }
            std::uint8_t* o = out.data() + std::size_t(y) * samples;
            // The table's index for the whole row first (many at once), then the lookups.
            std::int32_t* __restrict at = step.data();
            for (std::size_t i = 0; i < samples; ++i) at[i] = std::int32_t(std::min(std::max(total[i], 0.0f), 1.0f) * 4096.0f + 0.5f);
            for (std::uint32_t x = 0; x < dstW; ++x, o += 4, at += 4) {
                o[0] = fromLinear[std::size_t(at[0])];
                o[1] = fromLinear[std::size_t(at[1])];
                o[2] = fromLinear[std::size_t(at[2])];
                o[3] = 255;
            }
        }
    });
    return out;
}

std::vector<std::uint8_t> cropRgba8Planes(const std::uint8_t* src, std::size_t srcBytes, std::uint32_t srcW,
                                          std::uint32_t srcH, std::uint32_t x, std::uint32_t y, std::uint32_t w,
                                          std::uint32_t h) {
    const std::size_t plane = std::size_t(srcW) * srcH * 4u;
    if (!src || !plane || !w || !h || x > srcW || w > srcW - x || y > srcH || h > srcH - y) return {};
    const std::size_t planes = srcBytes / plane, row = std::size_t(w) * 4u;
    std::vector<std::uint8_t> out(planes * h * row);
    for (std::size_t p = 0; p < planes; ++p)
        for (std::uint32_t r = 0; r < h; ++r)
            std::memcpy(out.data() + (p * h + r) * row, src + p * plane + (std::size_t(y + r) * srcW + x) * 4u, row);
    return out;
}

}  // namespace rawrcam::encoding::jpeg
