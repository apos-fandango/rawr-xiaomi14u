// Star trails: a running combine (see include/rawr/astro_stack/Trails.h).
#include "rawr/astro_stack/Trails.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <limits>
#include <stdexcept>

#include "ImageOps.h"

namespace rawr::astro_stack {

using detail::parallelRows;
using detail::threadCount;

namespace {
double msSince(std::chrono::steady_clock::time_point t0) {
    return std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
}
}  // namespace

struct TrailsStack::State {
    TrailsConfig cfg;
    TrailsLog log;
    std::uint32_t W = 0, H = 0, W2 = 0, H2 = 0;
    unsigned T = 1;
    std::vector<float> sum;            // per pixel, black-subtracted
    std::vector<std::uint16_t> maxRaw;  // per pixel: the group's brightest frame's codes
    std::vector<float> maxL;           // per group: that frame's summed level (black-subtracted)
    std::vector<std::uint8_t> lone;    // per pixel: frames in which it stood out alone
    std::uint32_t n = 0;
    double noiseSum = 0;
    float clipCode[4] = {0, 0, 0, 0};

    int pos(std::uint32_t x, std::uint32_t y) const { return int((y & 1u) * 2u + (x & 1u)); }
    float noiseNow() const { return n ? float(noiseSum / n) : 0.0f; }
    std::uint32_t hotCount() const {
        return n < 3 ? 255u : std::max<std::uint32_t>(3u, std::uint32_t(std::ceil(cfg.hotShare * float(n))));
    }
    // The threshold a group's rise must pass, in sigmas of its summed noise: the expected largest of n noise samples
    // (sqrt(2 ln n)) plus the margin.
    float kSigma() const { return std::sqrt(2.0f * std::log(float(std::max<std::uint32_t>(n, 2u)))) + cfg.marginSigma; }

    // The combined values of the group at (gx, gy), black-subtracted. Returns true when the group came from the
    // maximum; `clipped` when it is to be written at full scale.
    bool combine(std::uint32_t gx, std::uint32_t gy, float out[4], bool& clipped) const {
        const float inv = 1.0f / float(n);
        float avg[4], mx[4];
        float lavg = 0;
        clipped = false;
        bool maxClipped = false;
        for (int j = 0; j < 4; ++j) {
            const std::size_t p = std::size_t(2 * gy + (j >> 1)) * W + 2 * gx + (j & 1);
            avg[j] = sum[p] * inv;
            mx[j] = float(maxRaw[p]) - cfg.black[j];
            lavg += avg[j];
            if (float(maxRaw[p]) >= clipCode[j]) maxClipped = true;
            if (avg[j] + cfg.black[j] >= clipCode[j]) clipped = true;  // a steady clipped light
            out[j] = avg[j];
        }
        if (n < 2) {
            for (int j = 0; j < 4; ++j) out[j] = mx[j];
            clipped = maxClipped;
            return false;
        }
        const float sigmaL = 2.0f * noiseNow();  // four pixels summed
        const float need = kSigma() * std::max(sigmaL, 1e-3f);
        const float rise = maxL[std::size_t(gy) * W2 + gx] - lavg;
        if (rise <= need) return false;
        // The same share of every channel's rise in that frame (its colour kept); the margin taken off so a trail ends
        // softly instead of at a noise edge.
        const float f = (rise - need) / rise;
        for (int j = 0; j < 4; ++j) out[j] = std::max(avg[j], avg[j] + f * (mx[j] - avg[j]));
        if (maxClipped) clipped = true;
        return true;
    }
};

TrailsStack::TrailsStack(const TrailsConfig& config, TrailsLog log) : s_(new State) {
    if (config.width < 8 || config.height < 8 || (config.width & 1u) || (config.height & 1u))
        throw std::runtime_error("trails: width and height must be even and at least 8");
    if (!(config.white > config.black[0]))
        throw std::runtime_error("trails: white must be above black");
    State& s = *s_;
    s.cfg = config;
    s.log = std::move(log);
    s.W = config.width;
    s.H = config.height;
    s.W2 = s.W / 2;
    s.H2 = s.H / 2;
    s.T = threadCount(config.threads);
    const std::size_t P = std::size_t(s.W) * s.H;
    s.sum.assign(P, 0.0f);
    s.maxRaw.assign(P, 0);
    s.maxL.assign(std::size_t(s.W2) * s.H2, -std::numeric_limits<float>::infinity());
    s.lone.assign(P, 0);
    for (int j = 0; j < 4; ++j)
        s.clipCode[j] = config.clipFraction > 0 ? config.clipFraction * config.white : std::numeric_limits<float>::max();
}

TrailsStack::~TrailsStack() = default;

std::uint32_t TrailsStack::frames() const { return s_->n; }
float TrailsStack::noise() const { return s_->noiseNow(); }

std::uint32_t TrailsStack::hotPixels() const {
    const State& s = *s_;
    const std::uint32_t need = s.hotCount();
    std::uint32_t c = 0;
    for (std::uint8_t v : s.lone) c += v >= need ? 1u : 0u;
    return c;
}

double TrailsStack::add(const std::uint16_t* frame) {
    const auto t0 = std::chrono::steady_clock::now();
    State& s = *s_;
    const std::uint32_t W = s.W, H = s.H;
    const TrailsConfig& c = s.cfg;
    auto val = [&](std::uint32_t x, std::uint32_t y) {
        return float(frame[std::size_t(y) * W + x]) - c.black[s.pos(x, y)];
    };

    // This frame's noise: same-colour neighbours two pixels apart, on a sample of rows (robust: stars and edges are
    // few). Their difference has sqrt(2) times one pixel's noise.
    {
        std::vector<float> d;
        d.reserve(std::size_t(W) * (H / 16 + 1));
        for (std::uint32_t y = 4; y + 4 < H; y += 16)
            for (std::uint32_t x = 4; x + 6 < W; x += 3) d.push_back(val(x, y) - val(x + 2, y));
        const float sigma = d.empty() ? 1.0f : detail::robustSigma(d) / std::sqrt(2.0f);
        s.noiseSum += std::max(sigma, 0.1f);
    }
    const float sigma = float(s.noiseSum / (s.n + 1));
    const float hotRise = c.hotSigma * sigma;

    parallelRows(s.H2, s.T, [&](std::uint32_t a, std::uint32_t b) {
        for (std::uint32_t gy = a; gy < b; ++gy) {
            for (std::uint32_t gx = 0; gx < s.W2; ++gx) {
                float L = 0;
                for (int j = 0; j < 4; ++j) {
                    const std::uint32_t x = 2 * gx + (j & 1), y = 2 * gy + (j >> 1);
                    const float v = val(x, y);
                    s.sum[std::size_t(y) * W + x] += v;
                    L += v;
                }
                float& ml = s.maxL[std::size_t(gy) * s.W2 + gx];
                if (L > ml) {
                    ml = L;
                    for (int j = 0; j < 4; ++j) {
                        const std::size_t p = std::size_t(2 * gy + (j >> 1)) * W + 2 * gx + (j & 1);
                        s.maxRaw[p] = frame[p];
                    }
                }
                // Lone bright pixels (hot): above all eight same-colour neighbours by hotSigma, and its four
                // different-colour neighbours not following (a star's light reaches them too).
                if (gx == 0 || gy == 0 || gx + 1 >= s.W2 || gy + 1 >= s.H2) continue;
                for (int j = 0; j < 4; ++j) {
                    const std::uint32_t x = 2 * gx + (j & 1), y = 2 * gy + (j >> 1);
                    const float v = val(x, y);
                    float m = -1e30f;
                    for (int dy = -2; dy <= 2; dy += 2)
                        for (int dx = -2; dx <= 2; dx += 2)
                            if (dx || dy) m = std::max(m, val(x + dx, y + dy));
                    const float rise = v - m;
                    if (rise <= hotRise) continue;
                    // Each different-colour neighbour against its own same-colour pair across the line to the pixel.
                    float follow = 0;
                    const int ox[4] = {-1, 1, 0, 0}, oy[4] = {0, 0, -1, 1};
                    for (int k = 0; k < 4; ++k) {
                        const int nx = int(x) + ox[k], ny = int(y) + oy[k];
                        if (nx < 2 || ny < 2 || nx + 2 >= int(W) || ny + 2 >= int(H)) continue;
                        const float pair = 0.5f * (val(std::uint32_t(nx + 2 * oy[k]), std::uint32_t(ny + 2 * ox[k])) +
                                                   val(std::uint32_t(nx - 2 * oy[k]), std::uint32_t(ny - 2 * ox[k])));
                        follow = std::max(follow, val(std::uint32_t(nx), std::uint32_t(ny)) - pair);
                    }
                    // A hot pixel leaks a little into one neighbour (about 30% on the X14U's dark frames).
                    if (follow < 0.4f * rise) {
                        std::uint8_t& l = s.lone[std::size_t(y) * W + x];
                        if (l < 255) ++l;
                    }
                }
            }
        }
    });
    ++s.n;
    return msSince(t0);
}

TrailsResult TrailsStack::render() const {
    const auto t0 = std::chrono::steady_clock::now();
    const State& s = *s_;
    if (s.n == 0) throw std::runtime_error("trails: no frames");
    const std::uint32_t W = s.W, H = s.H;
    const std::size_t P = std::size_t(W) * H;
    std::vector<float> out(P);
    std::vector<std::uint8_t> full(P, 0);
    std::atomic<std::uint32_t> trails{0};
    const std::size_t G = std::size_t(s.W2) * s.H2;
    std::vector<float> rise(G * 4, 0.0f);   // per group and position: the trail's rise over the average
    std::vector<std::uint8_t> isTrail(G, 0);
    parallelRows(s.H2, s.T, [&](std::uint32_t a, std::uint32_t b) {
        std::uint32_t t = 0;
        for (std::uint32_t gy = a; gy < b; ++gy)
            for (std::uint32_t gx = 0; gx < s.W2; ++gx) {
                float o[4];
                bool clipped = false;
                const bool tr = s.combine(gx, gy, o, clipped);
                if (tr) ++t;
                const std::size_t g = std::size_t(gy) * s.W2 + gx;
                for (int j = 0; j < 4; ++j) {
                    const std::size_t p = std::size_t(2 * gy + (j >> 1)) * W + 2 * gx + (j & 1);
                    const float avg = s.sum[p] / float(s.n);
                    out[p] = o[j];
                    full[p] = clipped ? 1 : 0;
                    if (tr && !clipped) rise[g * 4 + j] = o[j] - avg;
                }
                isTrail[g] = tr && !clipped;
            }
        trails.fetch_add(t, std::memory_order_relaxed);
    });
    // Trail colour over a neighbourhood: a star's light lands on different colour sites from frame to frame, so a
    // single group's colour is noisy; its rise keeps its own brightness but takes the colour of its trail around it.
    const int R = int(std::min<std::uint32_t>(s.cfg.colourRadius, 16u));
    if (R > 0) {
        std::vector<double> integ((std::size_t(s.W2) + 1) * (s.H2 + 1) * 4, 0.0);
        auto I = [&](std::uint32_t x, std::uint32_t y, int j) -> double& { return integ[((std::size_t(y) * (s.W2 + 1)) + x) * 4 + j]; };
        for (std::uint32_t y = 0; y < s.H2; ++y)
            for (std::uint32_t x = 0; x < s.W2; ++x)
                for (int j = 0; j < 4; ++j)
                    I(x + 1, y + 1, j) = rise[(std::size_t(y) * s.W2 + x) * 4 + j] + I(x, y + 1, j) + I(x + 1, y, j) - I(x, y, j);
        parallelRows(s.H2, s.T, [&](std::uint32_t a, std::uint32_t b) {
            for (std::uint32_t gy = a; gy < b; ++gy)
                for (std::uint32_t gx = 0; gx < s.W2; ++gx) {
                    const std::size_t g = std::size_t(gy) * s.W2 + gx;
                    if (!isTrail[g]) continue;
                    const std::uint32_t x0 = gx >= std::uint32_t(R) ? gx - R : 0, y0 = gy >= std::uint32_t(R) ? gy - R : 0;
                    const std::uint32_t x1 = std::min(s.W2, gx + R + 1), y1 = std::min(s.H2, gy + R + 1);
                    double c[4], tot = 0, own = 0;
                    for (int j = 0; j < 4; ++j) {
                        c[j] = std::max(0.0, I(x1, y1, j) - I(x0, y1, j) - I(x1, y0, j) + I(x0, y0, j));
                        tot += c[j];
                        own += rise[g * 4 + j];
                    }
                    if (tot <= 0 || own <= 0) continue;
                    for (int j = 0; j < 4; ++j) {
                        const std::size_t p = std::size_t(2 * gy + (j >> 1)) * W + 2 * gx + (j & 1);
                        out[p] = out[p] - rise[g * 4 + j] + float(own * c[j] / tot);
                    }
                }
        });
    }
    // Hot pixels, and what they leak into a neighbour (about 30% on the X14U's dark frames: steady, so it averages
    // in like scenery): both from their same-colour neighbours that aren't hot.
    const std::uint8_t need = std::uint8_t(std::min<std::uint32_t>(s.hotCount(), 255u));
    std::vector<std::uint8_t> conceal(P, 0);
    auto sameMean = [&](std::uint32_t x, std::uint32_t y) {
        double acc = 0;
        int cnt = 0;
        const int ox[4] = {-2, 2, 0, 0}, oy[4] = {0, 0, -2, 2};
        for (int k = 0; k < 4; ++k) {
            const int nx = int(x) + ox[k], ny = int(y) + oy[k];
            if (nx < 0 || ny < 0 || nx >= int(W) || ny >= int(H)) continue;
            acc += out[std::size_t(ny) * W + std::size_t(nx)];
            ++cnt;
        }
        return cnt ? float(acc / cnt) : 0.0f;
    };
    const float leakFloor = 4.0f * s.noiseNow() / std::sqrt(float(s.n));
    std::uint32_t hot = 0;
    for (std::uint32_t y = 0; y < H; ++y)
        for (std::uint32_t x = 0; x < W; ++x) {
            const std::size_t p = std::size_t(y) * W + x;
            if (s.lone[p] < need) continue;
            ++hot;
            conceal[p] = 1;
            const float rise = out[p] - sameMean(x, y);
            const int ox[4] = {-1, 1, 0, 0}, oy[4] = {0, 0, -1, 1};
            for (int k = 0; k < 4; ++k) {
                const int nx = int(x) + ox[k], ny = int(y) + oy[k];
                if (nx < 0 || ny < 0 || nx >= int(W) || ny >= int(H)) continue;
                const std::size_t q = std::size_t(ny) * W + std::size_t(nx);
                const float r = out[q] - sameMean(std::uint32_t(nx), std::uint32_t(ny));
                if (r > leakFloor && r > 0.1f * rise) conceal[q] = 1;
            }
        }
    for (std::uint32_t y = 0; y < H; ++y)
        for (std::uint32_t x = 0; x < W; ++x) {
            const std::size_t p = std::size_t(y) * W + x;
            if (!conceal[p]) continue;
            double acc = 0;
            int cnt = 0;
            for (int dy = -2; dy <= 2; dy += 2)
                for (int dx = -2; dx <= 2; dx += 2) {
                    const int nx = int(x) + dx, ny = int(y) + dy;
                    if ((!dx && !dy) || nx < 0 || ny < 0 || nx >= int(W) || ny >= int(H)) continue;
                    const std::size_t q = std::size_t(ny) * W + std::size_t(nx);
                    if (conceal[q]) continue;
                    acc += out[q];
                    ++cnt;
                }
            if (cnt) out[p] = float(acc / cnt);
            full[p] = 0;
        }
    TrailsResult r;
    r.frames = s.n;
    r.hotPixels = hot;
    r.trailGroups = trails.load();
    r.noise = s.noiseNow();
    r.thresholdSigma = s.kSigma();
    r.cfa.resize(P);
    const auto fullScale = std::uint16_t(std::clamp(std::lround(s.cfg.white * s.cfg.outputScale), 0L, 65535L));
    std::uint32_t clippedOut = 0;
    for (std::uint32_t y = 0; y < H; ++y)
        for (std::uint32_t x = 0; x < W; ++x) {
            const std::size_t p = std::size_t(y) * W + x;
            if (full[p]) {
                r.cfa[p] = fullScale;
                ++clippedOut;
            } else {
                r.cfa[p] = std::uint16_t(
                    std::clamp(std::lround((out[p] + s.cfg.black[s.pos(x, y)]) * s.cfg.outputScale), 0L, 65535L));
            }
        }
    r.clippedOut = clippedOut;
    r.ms = msSince(t0);
    if (s.log) {
        char line[256];
        std::snprintf(line, sizeof line,
                      "TRAILS_RENDER frames=%u hot=%u trailGroups=%u clippedOut=%u noise=%.2f k=%.2f ms=%.0f", r.frames,
                      r.hotPixels, r.trailGroups, r.clippedOut, double(r.noise), double(r.thresholdSigma), r.ms);
        s.log(line);
    }
    return r;
}

TrailsPreview TrailsStack::preview(std::uint32_t maxWidth, const float wbGains[4], float gain) const {
    const auto t0 = std::chrono::steady_clock::now();
    const State& s = *s_;
    TrailsPreview pv;
    if (s.n == 0 || maxWidth == 0) return pv;
    const std::uint32_t f = std::max<std::uint32_t>(1u, (s.W2 + maxWidth - 1) / maxWidth);  // groups per side
    pv.width = s.W2 / f;
    pv.height = s.H2 / f;
    const std::uint8_t need = std::uint8_t(std::min<std::uint32_t>(s.hotCount(), 255u));
    const float range = s.cfg.white - 0.25f * (s.cfg.black[0] + s.cfg.black[1] + s.cfg.black[2] + s.cfg.black[3]);
    std::vector<float> rgb(std::size_t(pv.width) * pv.height * 3);
    parallelRows(pv.height, s.T, [&](std::uint32_t a, std::uint32_t b) {
        for (std::uint32_t py = a; py < b; ++py)
            for (std::uint32_t px = 0; px < pv.width; ++px) {
                double acc[3] = {0, 0, 0};
                int cnt[3] = {0, 0, 0};
                for (std::uint32_t gy = py * f; gy < (py + 1) * f; ++gy)
                    for (std::uint32_t gx = px * f; gx < (px + 1) * f; ++gx) {
                        float o[4];
                        bool clipped = false;
                        s.combine(gx, gy, o, clipped);
                        for (int j = 0; j < 4; ++j) {
                            const std::size_t p = std::size_t(2 * gy + (j >> 1)) * s.W + 2 * gx + (j & 1);
                            if (s.lone[p] >= need) continue;
                            const int ch = s.cfg.colorAt[j];
                            acc[ch] += double(clipped ? range : o[j]) * wbGains[j];
                            ++cnt[ch];
                        }
                    }
                float* d = &rgb[(std::size_t(py) * pv.width + px) * 3];
                for (int ch = 0; ch < 3; ++ch) d[ch] = cnt[ch] ? float(acc[ch] / cnt[ch]) / range : 0.0f;
            }
    });
    // Brightness: the given gain, or the median's luma to a dark grey (0.02 linear, about 15% on screen), within 1x–64x.
    if (gain <= 0) {
        std::vector<float> luma;
        luma.reserve(rgb.size() / 3 / 4 + 1);
        for (std::size_t i = 0; i < rgb.size(); i += 12) luma.push_back(0.25f * rgb[i] + 0.5f * rgb[i + 1] + 0.25f * rgb[i + 2]);
        const float med = luma.empty() ? 0.0f : detail::medianOf(luma);
        gain = std::clamp(0.02f / std::max(med, 1e-6f), 1.0f, 64.0f);
    }
    pv.gain = gain;
    auto srgb = [](float v) {
        v = std::clamp(v, 0.0f, 1.0f);
        const float e = v <= 0.0031308f ? 12.92f * v : 1.055f * std::pow(v, 1.0f / 2.4f) - 0.055f;
        return std::uint8_t(std::lround(e * 255.0f));
    };
    pv.rgba.resize(std::size_t(pv.width) * pv.height * 4);
    for (std::size_t i = 0, n = std::size_t(pv.width) * pv.height; i < n; ++i) {
        pv.rgba[4 * i + 0] = srgb(rgb[3 * i + 0] * gain);
        pv.rgba[4 * i + 1] = srgb(rgb[3 * i + 1] * gain);
        pv.rgba[4 * i + 2] = srgb(rgb[3 * i + 2] * gain);
        pv.rgba[4 * i + 3] = 255;
    }
    pv.ms = msSince(t0);
    return pv;
}

}  // namespace rawr::astro_stack
