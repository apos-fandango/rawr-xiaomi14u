// X14U long burst (Jan 2, 2027): a frame of a .rraw as a picture, for the burst viewer, its video export and its stacks.
#include <algorithm>
#include <cmath>
#include <cstring>

#include "video/RawVideoConvert.h"

namespace rawrcam::video {
namespace {
// sRGB for 0..1 in 4096 steps.
const std::array<uint8_t, 4097>& srgbTable() {
    static const std::array<uint8_t, 4097> table = [] {
        std::array<uint8_t, 4097> t{};
        for (size_t i = 0; i < t.size(); ++i) {
            const double v = double(i) / 4096.0;
            const double s = v <= 0.0031308 ? 12.92 * v : 1.055 * std::pow(v, 1.0 / 2.4) - 0.055;
            t[i] = uint8_t(std::lround(std::clamp(s, 0.0, 1.0) * 255.0));
        }
        return t;
    }();
    return table;
}
// Colour of each 2x2 position: 0 R, 1 G, 2 B (CameraCharacteristics' CFA order).
constexpr int kColour[4][4] = {{0, 1, 1, 2}, {1, 0, 2, 1}, {1, 2, 0, 1}, {2, 1, 1, 0}};
// A camera's R, Gr, Gb, B at each 2x2 position.
constexpr int kPosition[4][4] = {{0, 1, 2, 3}, {1, 0, 3, 2}, {2, 3, 0, 1}, {3, 2, 1, 0}};
}  // namespace

size_t RawVideoConverter::useEveryFrame() {
    timeline_.resize(frames_.size());
    for (uint32_t i = 0; i < timeline_.size(); ++i) timeline_[i] = i;
    return timeline_.size();
}

bool RawVideoConverter::pictureSize(size_t index, int level, uint32_t& width, uint32_t& height) const {
    if (index >= timeline_.size()) return false;
    const FrameRef& f = frames_[timeline_[index]];
    uint32_t h5[5];
    if (f.bytes < 20 || !readAt(f.offset, h5, sizeof h5)) return false;
    level = std::clamp(level, 0, 6);
    width = h5[0] >> level;
    height = h5[1] >> level;
    return h5[0] >= 16 && h5[1] >= 16 && h5[0] <= 16384 && h5[1] <= 16384 && width > 0 && height > 0;
}

bool RawVideoConverter::picture(size_t index, int level, uint8_t* rgba, size_t strideBytes, std::string& error) {
    float expose;
    {
        std::lock_guard lock(exposeMutex_);
        if (expose_ <= 0) {
            double mean = 0;
            if (timeline_.empty() || !develop(timeline_.size() / 2, 4, 1, nullptr, 0, &mean, error)) return false;
            expose_ = float(std::clamp(0.17 / std::max(1e-4, mean), 1.0, 12.0));
        }
        expose = expose_;
    }
    return develop(index, level, expose, rgba, strideBytes, nullptr, error);
}

bool RawVideoConverter::develop(size_t index, int level, float expose, uint8_t* rgba, size_t strideBytes, double* meanGreen,
                                std::string& error) const {
    uint32_t width = 0, height = 0, outW = 0, outH = 0;
    if (!pictureSize(index, 0, width, height) || !pictureSize(index, level, outW, outH)) {
        error = "frame out of range";
        return false;
    }
    std::vector<uint16_t> raw(size_t(width) * height);
    if (!readRows(index, 0, height, raw.data(), error)) return false;
    const FrameRef& f = frames_[timeline_[index]];
    const RawDngParams& p = params_;
    const int cfa = std::clamp(p.cfa, 0, 3);
    std::array<double, 4> black = p.black;
    double white = p.white > 0 ? p.white : 65535.0;
    std::array<double, 3> neutral = p.neutral;
    const ShadingMap* shading = nullptr;
    if (const Meta* m = metaFor(f.ts)) {
        if (*std::max_element(m->blackRggb.begin(), m->blackRggb.end()) > 0)
            for (size_t i = 0; i < 4; ++i) black[i] = m->blackRggb[size_t(kPosition[cfa][i])];
        if (m->white > 0) white = m->white;
        if (m->neutral[0] > 0 && m->neutral[1] > 0 && m->neutral[2] > 0)
            neutral = {m->neutral[0], m->neutral[1], m->neutral[2]};
        if (m->shading && m->shading->cols >= 2 && m->shading->rows >= 2 && mapWidth_ > 0 && mapHeight_ > 0)
            shading = m->shading.get();
    }
    float wb[3], offset[4], scale[4];
    for (int c = 0; c < 3; ++c) wb[c] = float(1.0 / std::max(1e-3, neutral[size_t(c)]));
    for (int k = 0; k < 4; ++k) {
        offset[k] = float(black[size_t(k)]);
        scale[k] = float(1.0 / std::max(1.0, white - black[size_t(k)]));
    }
    // The mosaic as light: black off, white balanced, the lens's falloff taken out.
    std::vector<float> light(size_t(width) * height);
    std::vector<float> shade(size_t(width) * 2, 1.0f);  // this row's gain for each CFA column phase
    for (uint32_t y = 0; y < height; ++y) {
        if (shading && (y % 8 == 0)) {  // the map is smooth (17 x 13 points): every eighth row is enough
            const float v = std::clamp((float(y) + 4 - float(mapY_)) / float(mapHeight_), 0.0f, 1.0f) * float(shading->rows - 1);
            const uint32_t r0 = std::min(uint32_t(v), shading->rows - 2);
            const float fy = v - float(r0);
            for (uint32_t x = 0; x < width; ++x) {
                const float u = std::clamp((float(x) + 0.5f + float(areaX_ - mapX_)) / float(mapWidth_), 0.0f, 1.0f) *
                                float(shading->cols - 1);
                const uint32_t c0 = std::min(uint32_t(u), shading->cols - 2);
                const float fx = u - float(c0);
                const float* g = &shading->gains[(size_t(r0) * shading->cols + c0) * 4];
                const size_t down = size_t(shading->cols) * 4;
                for (uint32_t phase = 0; phase < 2; ++phase) {
                    const auto c = size_t(kPosition[cfa][phase * 2 + (x & 1)]);
                    shade[size_t(phase) * width + x] = (g[c] * (1 - fx) + g[c + 4] * fx) * (1 - fy) +
                                                       (g[down + c] * (1 - fx) + g[down + c + 4] * fx) * fy;
                }
            }
        }
        const uint16_t* in = &raw[size_t(y) * width];
        float* out = &light[size_t(y) * width];
        const float* s = &shade[size_t(y & 1) * width];
        const int a = int(y & 1) * 2, b = a + 1;
        const float ga = scale[a] * wb[kColour[cfa][a]], gb = scale[b] * wb[kColour[cfa][b]];
        for (uint32_t x = 0; x + 1 < width; x += 2) {
            out[x] = std::max(0.0f, (float(in[x]) - offset[a]) * ga * s[x]);
            out[x + 1] = std::max(0.0f, (float(in[x + 1]) - offset[b]) * gb * s[x + 1]);
        }
    }
    std::vector<uint16_t>().swap(raw);

    float cam[9] = {1, 0, 0, 0, 1, 0, 0, 0, 1};  // balanced camera RGB to linear sRGB
    if (p.forwardMatrix1.size() == 9) {
        static const double kXyzToSrgb[9] = {3.1338561, -1.6168667, -0.4906146, -0.9787684, 1.9161415,
                                             0.0334540, 0.0719453,  -0.2289914, 1.4052427};
        for (int r = 0; r < 3; ++r)
            for (int c = 0; c < 3; ++c) {
                double v = 0;
                for (int k = 0; k < 3; ++k) v += kXyzToSrgb[r * 3 + k] * p.forwardMatrix1[size_t(k * 3 + c)];
                cam[r * 3 + c] = float(v);
            }
    }
    const auto& srgb = srgbTable();
    // What each channel reads where the sensor clips; from 85 % of it a colour goes over to white.
    const float clipInv[3] = {1.0f / wb[0], 1.0f / wb[1], 1.0f / wb[2]};
    const auto put = [&](uint8_t* o, float r, float g, float b) {
        const float near = std::clamp((std::max({r * clipInv[0], g * clipInv[1], b * clipInv[2]}) - 0.85f) / 0.13f, 0.0f, 1.0f);
        if (near > 0) {
            const float m = std::max({r, g, b, 1.0f});
            r += (m - r) * near;
            g += (m - g) * near;
            b += (m - b) * near;
        }
        const float in[3] = {r, g, b};
        for (int c = 0; c < 3; ++c) {
            const float v = std::max(0.0f, (cam[c * 3] * in[0] + cam[c * 3 + 1] * in[1] + cam[c * 3 + 2] * in[2]) * expose);
            const float soft = 1.25f * v / (1.0f + 0.25f * v);  // lifted highlights roll off instead of clipping hard
            o[c] = srgb[size_t(std::min(1.0f, soft) * 4096.0f)];
        }
        o[3] = 255;
    };

    level = std::clamp(level, 0, 6);
    if (level > 0) {
        // Each output pixel is the mean of the 2^level x 2^level pixels it covers, colour by colour.
        const uint32_t step = 1u << level;
        std::vector<float> sums(size_t(outW) * 3);
        const float perG = 2.0f / float(step * step), perRb = 4.0f / float(step * step);
        double total = 0;
        for (uint32_t oy = 0; oy < outH; ++oy) {
            std::fill(sums.begin(), sums.end(), 0.0f);
            for (uint32_t y = oy * step; y < (oy + 1) * step; ++y) {
                const float* in = &light[size_t(y) * width];
                const auto ca = size_t(kColour[cfa][(y & 1) * 2]), cb = size_t(kColour[cfa][(y & 1) * 2 + 1]);
                for (uint32_t ox = 0; ox < outW; ++ox) {
                    float a = 0, b = 0;
                    for (uint32_t x = ox * step; x < (ox + 1) * step; x += 2) {
                        a += in[x];
                        b += in[x + 1];
                    }
                    sums[size_t(ox) * 3 + ca] += a;
                    sums[size_t(ox) * 3 + cb] += b;
                }
            }
            for (uint32_t ox = 0; ox < outW; ++ox) {
                const float* s = &sums[size_t(ox) * 3];
                total += double(std::min(1.0f, s[1] * perG));
                if (rgba) put(rgba + size_t(oy) * strideBytes + size_t(ox) * 4, s[0] * perRb, s[1] * perG, s[2] * perRb);
            }
        }
        if (meanGreen) *meanGreen = total / (double(outW) * outH);
        return true;
    }
    if (!rgba) return true;
    // Every pixel: Malvar, He and Cutler's linear demosaic (2004), 5 x 5, mirrored at the edges.
    const auto mirror = [](int v, int n) { return v < 0 ? -v : v >= n ? 2 * n - 2 - v : v; };
    const int w = int(width), h = int(height);
    for (int y = 0; y < h; ++y) {
        const float* r[5];
        for (int k = 0; k < 5; ++k) r[k] = &light[size_t(mirror(y + k - 2, h)) * width];
        uint8_t* o = rgba + size_t(y) * strideBytes;
        const bool rowHasRed = kColour[cfa][(y & 1) * 2] == 0 || kColour[cfa][(y & 1) * 2 + 1] == 0;
        for (int x = 0; x < w; ++x) {
            const int l2 = mirror(x - 2, w), l1 = mirror(x - 1, w), r1 = mirror(x + 1, w), r2 = mirror(x + 2, w);
            const int colour = kColour[cfa][(y & 1) * 2 + (x & 1)];
            const float c = r[2][x];
            float red, green, blue;
            if (colour == 1) {
                const float side = r[2][l1] + r[2][r1], updown = r[1][x] + r[3][x];
                const float diagonal = r[1][l1] + r[1][r1] + r[3][l1] + r[3][r1];
                const float farSide = r[2][l2] + r[2][r2], farUp = r[0][x] + r[4][x];
                const float along = (5 * c + 4 * side - diagonal - farSide + 0.5f * farUp) / 8;
                const float across = (5 * c + 4 * updown - diagonal - farUp + 0.5f * farSide) / 8;
                green = c;
                red = rowHasRed ? along : across;
                blue = rowHasRed ? across : along;
            } else {
                const float cross = r[1][x] + r[3][x] + r[2][l1] + r[2][r1];
                const float diagonal = r[1][l1] + r[1][r1] + r[3][l1] + r[3][r1];
                const float far = r[0][x] + r[4][x] + r[2][l2] + r[2][r2];
                green = (4 * c + 2 * cross - far) / 8;
                const float other = (6 * c + 2 * diagonal - 1.5f * far) / 8;
                red = colour == 0 ? c : other;
                blue = colour == 0 ? other : c;
            }
            put(o + size_t(x) * 4, std::max(0.0f, red), std::max(0.0f, green), std::max(0.0f, blue));
        }
    }
    return true;
}

}  // namespace rawrcam::video
