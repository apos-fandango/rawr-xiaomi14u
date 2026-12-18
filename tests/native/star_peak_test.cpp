// X14U Night star peaking (Dec 18): host test of session/StarPeak on a synthetic sky.
// Stars (a Gaussian core blurred by a defocus disk 12 px wide per dioptre, as estimated for the 1x at f/1.63) with
// shot and read noise, averaged as the viewfinder does; the lens swept through focus and back. Checks: the fit finds
// the sharpest point within 0.02 D, no green ring 0.15 D off once fitted, green at the peak, no ring on a hot pixel.
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <random>
#include <vector>

#include "session/StarPeak.h"

namespace {
constexpr int W = 400, H = 400;
constexpr float kPeakD = 0.62f;  // the lens scale's true focus (the X14U's 1x reads ~0.6 D at infinity)

struct Star {
    float x, y, flux;
};

// One frame: stars defocused by |d - kPeakD|, sky, shot noise (5 DN per electron) and read noise.
std::vector<float> render(const std::vector<Star>& stars, float d, std::mt19937& rng, float readNoise, bool hotPixel) {
    std::vector<float> img(std::size_t(W) * H, 0.0f);
    const float sigma = 1.6f, disk = std::fabs(d - kPeakD) * 12.0f / 2.0f;  // core sigma, disk radius (px)
    for (const auto& s : stars) {
        // Sampled on a 2x2 sub-grid per pixel within 14 px of the star.
        double norm = 0;
        std::vector<double> tmp(29 * 29, 0.0);
        for (int py = -14; py <= 14; ++py)
            for (int px = -14; px <= 14; ++px) {
                double v = 0;
                for (int sy = 0; sy < 2; ++sy)
                    for (int sx = 0; sx < 2; ++sx) {
                        const double ox = px + (sx + .5) / 2 - .5 - (s.x - std::floor(s.x));
                        const double oy = py + (sy + .5) / 2 - .5 - (s.y - std::floor(s.y));
                        // Gaussian core convolved with a disk: a disk's area of Gaussians (6 x 6 samples of the disk).
                        if (disk < .3f) {
                            v += std::exp(-(ox * ox + oy * oy) / (2 * sigma * sigma));
                        } else {
                            for (int a = 0; a < 6; ++a)
                                for (int b = 0; b < 6; ++b) {
                                    const double dx = (a + .5) / 6 * 2 - 1, dy = (b + .5) / 6 * 2 - 1;
                                    if (dx * dx + dy * dy > 1) continue;
                                    const double ex = ox - dx * disk, ey = oy - dy * disk;
                                    v += std::exp(-(ex * ex + ey * ey) / (2 * sigma * sigma));
                                }
                        }
                    }
                tmp[std::size_t((py + 14) * 29 + px + 14)] = v;
                norm += v;
            }
        const int cx = int(std::floor(s.x)), cy = int(std::floor(s.y));
        for (int py = -14; py <= 14; ++py)
            for (int px = -14; px <= 14; ++px) {
                const int x = cx + px, y = cy + py;
                if (x < 0 || y < 0 || x >= W || y >= H) continue;
                img[std::size_t(y) * W + x] += float(s.flux * tmp[std::size_t((py + 14) * 29 + px + 14)] / norm);
            }
    }
    std::normal_distribution<float> read(0.0f, readNoise);
    const float sky = 18.0f, gain = 5.0f;
    for (auto& v : img) {
        std::poisson_distribution<int> shot((v + sky) / gain);
        v = float(shot(rng)) * gain + read(rng) - sky;
    }
    if (hotPixel) img[std::size_t(300) * W + 100] += 3000.0f;
    return img;
}

int failures = 0;
void check(bool ok, const char* what) {
    std::printf("%s %s\n", ok ? "ok  " : "FAIL", what);
    if (!ok) ++failures;
}
}  // namespace

int main() {
    std::mt19937 rng(7);
    std::uniform_real_distribution<float> pos(30, W - 30);
    std::vector<Star> stars;
    // Three bright stars (a 1 s viewfinder frame's flux, raw DN) and fainter ones.
    stars.push_back({200.3f, 200.6f, 15000});
    stars.push_back({120.7f, 300.2f, 7500});
    stars.push_back({300.1f, 90.4f, 4000});
    for (int i = 0; i < 40; ++i) stars.push_back({pos(rng), pos(rng), 300.0f + 20.0f * i});

    rawrcam::starpeak::StarPeakTracker tracker;
    std::vector<float> sweep;
    for (float d = 0.92f; d > 0.32f; d -= 0.02f) sweep.push_back(d);  // from near to far past the peak
    for (float d = 0.34f; d <= 0.62f + 1e-4f; d += 0.02f) sweep.push_back(d);  // and back
    bool greenFarOff = false, hotRing = false;
    for (float d : sweep) {
        tracker.lensMoved();
        for (int k = 0; k < 2; ++k) {
            // 2 frames of 1 s averaged (the viewfinder's window).
            auto a = render(stars, d, rng, 10.0f, true);
            const auto b = render(stars, d, rng, 10.0f, true);
            for (std::size_t i = 0; i < a.size(); ++i) a[i] = .5f * (a[i] + b[i]);
            tracker.measure(a.data(), W, H, 15000.0f, d);
            for (const auto& s : tracker.stars()) {
                if (s.ring && std::fabs(s.x - 100.5f) < 2 && std::fabs(s.y - 300.5f) < 2) hotRing = true;
                if (tracker.fit().valid && s.ring && s.colour >= .95f && std::fabs(d - kPeakD) >= .15f) greenFarOff = true;
            }
        }
    }
    const auto& fit = tracker.fit();
    std::printf("fit valid=%d d0=%.3f (true %.3f) err=%.3f points=%d stars=%d\n", fit.valid, fit.d0, kPeakD, fit.errD,
                fit.points, fit.stars);
    check(fit.valid, "the sweep gives a fit");
    check(std::fabs(fit.d0 - kPeakD) <= .02f, "the fit's sharpest point within 0.02 D");
    check(!greenFarOff, "no green ring 0.15 D or more off once fitted");
    check(!hotRing, "no ring on a hot pixel");
    int green = 0, rings = 0;
    for (const auto& s : tracker.stars())
        if (s.ring) {
            ++rings;
            if (s.colour >= .95f) ++green;
        }
    std::printf("at the peak: rings=%d green=%d\n", rings, green);
    check(rings >= 1 && green == rings, "every ring green at the peak");
    return failures ? 1 : 0;
}
