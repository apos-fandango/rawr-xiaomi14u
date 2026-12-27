#include "develop/HotPixelConceal.h"

#include <algorithm>
#include <array>
#include <cstdlib>
#include <atomic>
#include <cmath>
#include <thread>

namespace rawrcam::develop {

std::size_t concealHotPixelsInPackedRaw16(std::vector<uint8_t>& raw16, uint32_t width, uint32_t height,
                                          const std::vector<int32_t>& hotPixelMap) noexcept {
    if (width == 0 || height == 0 || hotPixelMap.size() < 2) return 0;
    const std::size_t expectBytes = static_cast<std::size_t>(width) * height * sizeof(uint16_t);
    if (raw16.size() != expectBytes) return 0;
    auto* pixels = reinterpret_cast<uint16_t*>(raw16.data());

    std::size_t concealed = 0;
    const int32_t w = static_cast<int32_t>(width);
    const int32_t h = static_cast<int32_t>(height);
    for (std::size_t i = 0; i + 1 < hotPixelMap.size(); i += 2) {
        const int32_t x = hotPixelMap[i];
        const int32_t y = hotPixelMap[i + 1];
        if (x < 0 || y < 0 || x >= w || y >= h) continue;
        // Same Bayer-phase neighbors at distance 2 so color plane is preserved.
        std::array<uint16_t, 4> candidates{};
        std::size_t n = 0;
        if (x - 2 >= 0) candidates[n++] = pixels[static_cast<std::size_t>(y) * width + (x - 2)];
        if (x + 2 < w) candidates[n++] = pixels[static_cast<std::size_t>(y) * width + (x + 2)];
        if (y - 2 >= 0) candidates[n++] = pixels[static_cast<std::size_t>(y - 2) * width + x];
        if (y + 2 < h) candidates[n++] = pixels[static_cast<std::size_t>(y + 2) * width + x];
        if (n == 0) continue;
        std::sort(candidates.begin(), candidates.begin() + n);
        const uint16_t median = (n % 2 == 1)
                                    ? candidates[n / 2]
                                    : static_cast<uint16_t>((candidates[n / 2 - 1] + candidates[n / 2] + 1) / 2);
        pixels[static_cast<std::size_t>(y) * width + x] = median;
        ++concealed;
    }
    return concealed;
}

std::size_t concealClustersInPackedRaw16(std::vector<uint8_t>& raw16, uint32_t width, uint32_t height,
                                         const std::vector<int32_t>& sites) noexcept {
    if (width == 0 || height == 0 || sites.size() < 2) return 0;
    if (raw16.size() != static_cast<std::size_t>(width) * height * sizeof(uint16_t)) return 0;
    auto* pixels = reinterpret_cast<uint16_t*>(raw16.data());
    const int32_t w = static_cast<int32_t>(width), h = static_cast<int32_t>(height);
    std::size_t concealed = 0;
    for (std::size_t i = 0; i + 1 < sites.size(); i += 2) {
        const int32_t x = sites[i], y = sites[i + 1];
        if (x < 0 || y < 0 || x >= w || y >= h) continue;
        std::array<uint16_t, 16> ring{};
        std::size_t n = 0;
        for (int32_t dy = -4; dy <= 4; dy += 2)
            for (int32_t dx = -4; dx <= 4; dx += 2) {
                if (std::abs(dx) != 4 && std::abs(dy) != 4) continue;
                const int32_t qx = x + dx, qy = y + dy;
                if (qx < 0 || qy < 0 || qx >= w || qy >= h) continue;
                ring[n++] = pixels[static_cast<std::size_t>(qy) * width + qx];
            }
        if (n == 0) continue;
        std::sort(ring.begin(), ring.begin() + n);
        pixels[static_cast<std::size_t>(y) * width + x] =
            (n % 2 == 1) ? ring[n / 2] : static_cast<uint16_t>((ring[n / 2 - 1] + ring[n / 2] + 1) / 2);
        ++concealed;
    }
    return concealed;
}

std::vector<int32_t> detectHotPixelsInPackedRaw16(const std::vector<uint8_t>& raw16, uint32_t width, uint32_t height,
                                                  float blackLevel, float whiteLevel, const HotPixelRule& rule,
                                                  std::size_t maxPoints) noexcept {
    std::vector<int32_t> out;
    if (width < 8 || height < 8 || raw16.size() != std::size_t(width) * height * sizeof(uint16_t) ||
        !(whiteLevel > blackLevel))
        return out;
    try {
        const auto* px = reinterpret_cast<const uint16_t*>(raw16.data());
        const float range = whiteLevel - blackLevel;
        // Floor in signal units: ~1.5% of the range (about 15 codes at 10 bits) keeps noise out.
        const float floorv = rule.floor * range;
        const float deadFloor = 0.015f * range;
        const float ratio = std::max(rule.ratio, 1.0f), below = 1.0f / ratio;
        const unsigned threads = std::max(1u, std::min(8u, std::thread::hardware_concurrency()));
        std::vector<std::vector<int32_t>> found(threads);
        const uint32_t rows = height - 4;
        std::vector<std::thread> pool;
        for (unsigned t = 0; t < threads; ++t) {
            pool.emplace_back([&, t] {
                auto& list = found[t];
                const uint32_t y0 = 2 + rows * t / threads, y1 = 2 + rows * (t + 1) / threads;
                for (uint32_t y = y0; y < y1; ++y) {
                    const uint16_t* r = px + std::size_t(y) * width;
                    for (uint32_t x = 2; x + 2 < width; ++x) {
                        // Nov 19: the same test as before with early exits (most pixels fail at the first neighbour), so
                        // the DNG writer and the merges' CPU paths can afford it. Results are identical (host test on
                        // the 3.2x dark DNGs and on bright test frames with planted defects).
                        const float v = float(r[x]) - blackLevel;
                        const std::size_t w = width;
                        const uint16_t* n[8] = {r + x - 2, r + x + 2, r + x - 2 * w, r + x + 2 * w,
                                                r + x - 2 * w - 2, r + x - 2 * w + 2, r + x + 2 * w - 2, r + x + 2 * w + 2};
                        bool defect = false;
                        // Hot: v > ratio * max(hi, 0) + floor, i.e. every neighbour (black subtracted) below (v - floor) / ratio,
                        // and v above floor (for hi < 0).
                        if (v > floorv) {
                            const float limit = below * (v - floorv) + blackLevel;
                            bool hot = true;
                            for (const uint16_t* k : n)
                                if (float(*k) >= limit) {
                                    hot = false;
                                    break;
                                }
                            if (hot) {
                                // The adjacent (other colour) pixels must not carry the peak too.
                                const float a = std::max(std::max(float(r[x - 1]), float(r[x + 1])),
                                                         std::max(float(r[x - w]), float(r[x + w]))) - blackLevel;
                                if (v > ratio * std::max(a, 0.0f) + floorv) defect = true;
                                else goto next;  // hot test passed, so the dead test is skipped (as before)
                            }
                        }
                        {
                            // Dead: lo > 4 floor and v < 0.35 lo: every neighbour above both.
                            const float need = std::max(4.0f * deadFloor, v / 0.35f) + blackLevel;
                            bool dead = !defect;
                            if (dead)
                                for (const uint16_t* k : n)
                                    if (!(float(*k) > need)) {
                                        dead = false;
                                        break;
                                    }
                            if (dead) {
                                const float a = std::min(std::min(float(r[x - 1]), float(r[x + 1])),
                                                         std::min(float(r[x - w]), float(r[x + w]))) - blackLevel;
                                defect = v < 0.35f * a;  // dead: its neighbours of every colour are lit
                            }
                        }
                        if (defect) {
                            list.push_back(int32_t(x));
                            list.push_back(int32_t(y));
                            if (list.size() / 2 > maxPoints) return;
                        }
                    next:;
                    }
                }
            });
        }
        for (auto& th : pool) th.join();
        std::size_t total = 0;
        for (const auto& l : found) total += l.size() / 2;
        if (total > maxPoints) return {};
        out.reserve(total * 2);
        for (const auto& l : found) out.insert(out.end(), l.begin(), l.end());
    } catch (...) {
        out.clear();
    }
    return out;
}

std::vector<int32_t> findPairedHotPixels(const std::vector<uint8_t>& raw16, uint32_t width, uint32_t height, float black,
                                         float white, const HotPixelRule& rule) noexcept {
    // Paulo Gonçalves (utalpt/rawr, xiaomi-17u, 14f81de2 / cdbb1376 / 858a54f4): the same test, rows split over threads
    // (Dec 10: 200 ms per single photo with it single-threaded beside the other finders).
    std::vector<int32_t> out;
    if (width < 5 || height < 5) return out;
    if (raw16.size() != static_cast<std::size_t>(width) * height * sizeof(uint16_t)) return out;
    try {
        const auto* px = reinterpret_cast<const uint16_t*>(raw16.data());
        const float scale = std::max(1.0f, (white - black) / 959.0f);
        const float minLevel = std::max(20.0f * scale, rule.floor * (white - black));
        const float floorLevel = 2.0f * scale;
        const int32_t w = static_cast<int32_t>(width), h = static_cast<int32_t>(height);
        const unsigned threads = std::max(1u, std::min(8u, std::thread::hardware_concurrency()));
        std::vector<std::vector<int32_t>> found(threads);
        std::vector<std::thread> pool;
        const int32_t rows = h - 4;
        for (unsigned t = 0; t < threads; ++t) {
            pool.emplace_back([&, t] {
                auto& list = found[t];
                const int32_t y0 = 2 + int32_t(int64_t(rows) * t / threads), y1 = 2 + int32_t(int64_t(rows) * (t + 1) / threads);
                for (int32_t y = y0; y < y1; ++y) {
                    const uint16_t* row = px + static_cast<std::size_t>(y) * width;
                    for (int32_t x = 2; x < w - 2; ++x) {
                        const float v = float(row[x]) - black;
                        if (v <= minLevel) continue;
                        const float limit = v / 3.0f;
                        const float pairLimit = v;
                        bool hot = true;
                        int32_t partners = 0, partnerX = 0, partnerY = 0;
                        for (int32_t dy = -2; dy <= 2 && hot; ++dy) {
                            const uint16_t* r = px + static_cast<std::size_t>(y + dy) * width;
                            for (int32_t dx = -2; dx <= 2; ++dx) {
                                if (dx == 0 && dy == 0) continue;
                                const bool same = (dx & 1) == 0 && (dy & 1) == 0;
                                const bool near = dx >= -1 && dx <= 1 && dy >= -1 && dy <= 1;
                                if (!same && !near) continue;
                                const float n = std::max(float(r[x + dx]) - black, floorLevel);
                                if (n < limit) continue;
                                if (!same && n <= pairLimit && partners == 0) {
                                    partners = 1;
                                    partnerX = x + dx;
                                    partnerY = y + dy;
                                    continue;
                                }
                                hot = false;
                                break;
                            }
                        }
                        if (hot) {
                            list.push_back(x);
                            list.push_back(y);
                            if (partners) {
                                list.push_back(partnerX);
                                list.push_back(partnerY);
                            }
                        }
                    }
                }
            });
        }
        for (auto& th : pool) th.join();
        for (const auto& l : found) out.insert(out.end(), l.begin(), l.end());
    } catch (...) {
        out.clear();
    }
    return out;
}

std::vector<int32_t> findStandoutCandidates(const std::vector<uint8_t>& raw16, uint32_t width, uint32_t height,
                                            float black, float white, std::size_t maxPoints) noexcept {
    std::vector<int32_t> out;
    if (width < 8 || height < 8 || raw16.size() != std::size_t(width) * height * sizeof(uint16_t) || !(white > black))
        return out;
    try {
        const auto* px = reinterpret_cast<const uint16_t*>(raw16.data());
        const std::size_t W = width;
        auto excess = [&](uint32_t x, uint32_t y) {
            const uint16_t* r = px + std::size_t(y) * W;
            float n[8] = {float(r[x - 2]), float(r[x + 2]), float(r[x - 2 * W]), float(r[x + 2 * W]),
                          float(r[x - 2 * W - 2]), float(r[x - 2 * W + 2]), float(r[x + 2 * W - 2]), float(r[x + 2 * W + 2])};
            std::nth_element(n, n + 4, n + 8);
            const float hi = n[4];
            const float lo = *std::max_element(n, n + 4);
            return float(r[x]) - 0.5f * (lo + hi);
        };
        // The robust spread of that difference, from a sparse grid.
        std::vector<float> d;
        for (uint32_t y = 2; y + 2 < height; y += 9)
            for (uint32_t x = 2; x + 2 < width; x += 9) d.push_back(excess(x, y));
        if (d.size() < 100) return out;
        std::nth_element(d.begin(), d.begin() + d.size() / 2, d.end());
        const float med = d[d.size() / 2];
        for (float& v : d) v = std::fabs(v - med);
        std::nth_element(d.begin(), d.begin() + d.size() / 2, d.end());
        const float sigma = 1.4826f * d[d.size() / 2] + 0.5f;
        const float thr = std::max(10.0f * sigma, 0.02f * (white - black));
        const unsigned threads = std::max(1u, std::min(8u, std::thread::hardware_concurrency()));
        std::vector<std::vector<int32_t>> found(threads);
        std::atomic<std::size_t> total{0};
        std::vector<std::thread> pool;
        const uint32_t rows = height - 4;
        for (unsigned t = 0; t < threads; ++t) {
            pool.emplace_back([&, t] {
                auto& list = found[t];
                const uint32_t y0 = 2 + rows * t / threads, y1 = 2 + rows * (t + 1) / threads;
                for (uint32_t y = y0; y < y1; ++y) {
                    const uint16_t* r = px + std::size_t(y) * W;
                    for (uint32_t x = 2; x + 2 < width; ++x) {
                        // Cheap first: over both horizontal same-colour neighbours by the threshold.
                        const float v = float(r[x]);
                        if (v - float(r[x - 2]) <= thr || v - float(r[x + 2]) <= thr) continue;
                        const float e = excess(x, y);
                        if (e <= thr) continue;
                        const float vb = v - black;
                        const float a = std::max(std::max(float(r[x - 1]), float(r[x + 1])),
                                                 std::max(float(r[x - W]), float(r[x + W]))) - black;
                        if (a >= 0.5f * vb) continue;
                        list.push_back(int32_t(x));
                        list.push_back(int32_t(y));
                        if (total.fetch_add(1) + 1 > maxPoints) return;
                    }
                }
            });
        }
        for (auto& th : pool) th.join();
        if (total.load() > maxPoints) return {};
        for (const auto& l : found) out.insert(out.end(), l.begin(), l.end());
    } catch (...) {
        out.clear();
    }
    return out;
}

}  // namespace rawrcam::develop
