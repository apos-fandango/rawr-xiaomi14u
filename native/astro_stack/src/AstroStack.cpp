// Astro stack: hot pixels from the run, stars matched to the reference, a star-aligned (sky) and a fixed (ground)
// stack with per-pixel median / MAD rejection, and a sky mask that joins them. See AstroStack.h for credits and
// tools/astro for the Python reference.
//
// The frames are never all in memory: each pass reads them in row windows (strips), so a 16-frame 12 MP run needs
// the strip buffers plus the full-resolution sky and ground results.
#include "rawr/astro_stack/AstroStack.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdarg>
#include <cstdio>
#include <stdexcept>

#include "ImageOps.h"

namespace rawr::astro_stack {
using namespace detail;

namespace {
std::string fmt(const char* f, ...) __attribute__((format(printf, 1, 2)));
std::string fmt(const char* f, ...) {
    char buf[512];
    va_list ap;
    va_start(ap, f);
    std::vsnprintf(buf, sizeof buf, f, ap);
    va_end(ap);
    return buf;
}

// Insertion sort for short arrays (std::sort on them trips GCC's -Warray-bounds).
inline void sortSmall(float* v, int n) {
    for (int i = 1; i < n; ++i) {
        const float x = v[i];
        int j = i - 1;
        while (j >= 0 && v[j] > x) {
            v[j + 1] = v[j];
            --j;
        }
        v[j + 1] = x;
    }
}

inline float medianSorted(const float* v, int n) { return n % 2 ? v[n / 2] : 0.5f * (v[n / 2 - 1] + v[n / 2]); }

// Same-colour neighbours are 2 px away; at the image border they mirror inward on the same colour.
inline int mirror(int v, int n) {
    if (v < 0) return -v;
    if (v >= n) return 2 * (n - 1) - v;
    return v;
}

// A window of rows [y0, y1) of one frame.
struct Rows {
    int y0 = 0, y1 = 0;
    std::vector<std::uint16_t> codes;
    const std::uint16_t* row(int y, std::uint32_t w) const { return &codes[std::size_t(y - y0) * w]; }
};

struct Reader {
    const ReadRows& read;
    std::uint32_t w, h;
    std::uint64_t bytes = 0;
    void fill(std::uint32_t i, int y0, int y1, Rows& r) {
        y0 = std::max(0, y0);
        y1 = std::min(int(h), y1);
        r.y0 = y0;
        r.y1 = std::max(y0, y1);
        r.codes.resize(std::size_t(r.y1 - r.y0) * w);
        if (r.y1 > r.y0) read(i, std::uint32_t(y0), std::uint32_t(r.y1 - r.y0), r.codes.data());
        bytes += std::uint64_t(r.codes.size()) * 2;
    }
};

// Residual of pixel (x, y) against the median of its 8 same-colour neighbours; the window holds rows y-2..y+2 (or
// the image border).
inline float residualAt(const Rows& r, std::uint32_t w, std::uint32_t h, int x, int y) {
    float nb[8];
    int k = 0;
    for (int dy = -2; dy <= 2; dy += 2)
        for (int dx = -2; dx <= 2; dx += 2) {
            if (!dx && !dy) continue;
            nb[k++] = r.row(mirror(y + dy, int(h)), w)[mirror(x + dx, int(w))];
        }
    sortSmall(nb, 8);
    return float(r.row(y, w)[x]) - 0.5f * (nb[3] + nb[4]);
}

// Hot pixels in the window's rows [ya, yb) replaced by the median of their same-colour neighbours that are not hot.
void conceal(Rows& r, std::uint32_t w, std::uint32_t h, const std::vector<std::uint8_t>& isHot, int ya, int yb) {
    ya = std::max(ya, r.y0);
    yb = std::min(yb, r.y1);
    std::vector<std::pair<std::size_t, std::uint16_t>> fixes;
    float nb[8];
    for (int y = ya; y < yb; ++y)
        for (int x = 0; x < int(w); ++x) {
            if (!isHot[std::size_t(y) * w + std::size_t(x)]) continue;
            int k = 0;
            for (int pass = 0; pass < 2 && !k; ++pass)
                for (int dy = -2; dy <= 2; dy += 2)
                    for (int dx = -2; dx <= 2; dx += 2) {
                        if (!dx && !dy) continue;
                        const int yy = mirror(y + dy, int(h)), xx = mirror(x + dx, int(w));
                        if (yy < r.y0 || yy >= r.y1) continue;
                        if (pass == 0 && isHot[std::size_t(yy) * w + std::size_t(xx)]) continue;
                        nb[k++] = r.row(yy, w)[xx];
                    }
            if (!k) continue;
            sortSmall(nb, k);
            fixes.push_back({std::size_t(y - r.y0) * w + std::size_t(x), std::uint16_t(std::lround(medianSorted(nb, k)))});
        }
    for (const auto& [i, v] : fixes) r.codes[i] = v;
}

// Bilinear sample of frame window r at reference CFA pixel (x, y) through inv (reference -> frame), on the pixel's own
// colour plane. False outside the frame or the window.
inline bool sampleWarped(const Rows& r, std::uint32_t w, const Affine& inv, int x, int y, float& out) {
    double qx, qy;
    inv.apply(double(x), double(y), qx, qy);
    const int px = x & 1, py = y & 1;
    const double u = (qx - px) * 0.5, v = (qy - py) * 0.5;  // plane coordinates
    const int u0 = int(std::floor(u)), v0 = int(std::floor(v));
    const int ya = 2 * v0 + py, yb = ya + 2;
    const int xa = 2 * u0 + px, xb = xa + 2;
    if (xa < 0 || xb >= int(w) || ya < r.y0 || yb >= r.y1) return false;
    const float fu = float(u - u0), fv = float(v - v0);
    const std::uint16_t* r0 = r.row(ya, w);
    const std::uint16_t* r1 = r.row(yb, w);
    out = (float(r0[xa]) * (1 - fu) + float(r0[xb]) * fu) * (1 - fv) + (float(r1[xa]) * (1 - fu) + float(r1[xb]) * fu) * fv;
    return true;
}

// Rejection around the median (Siril-style, MAD as the scale): the mean of the kept values, and the plain variance
// of all of them (how much the stack moves here, for the sky mask).
inline void clipStack(float* v, int n, float k, float floorSigma, float& mean, float& rawVar) {
    if (n <= 0) {
        mean = 0;
        rawVar = 1e30f;
        return;
    }
    double s = 0, s2 = 0;
    for (int i = 0; i < n; ++i) {
        s += v[i];
        s2 += double(v[i]) * v[i];
    }
    const double m = s / n;
    rawVar = float(std::max(0.0, s2 / n - m * m));
    if (n < 3) {
        mean = float(m);
        return;
    }
    sortSmall(v, n);
    const float med = medianSorted(v, n);
    float dev[64];
    for (int i = 0; i < n; ++i) dev[i] = std::fabs(v[i] - med);
    sortSmall(dev, n);
    const float sigma = std::max(1.4826f * medianSorted(dev, n), floorSigma);
    double ks = 0;
    int kn = 0;
    for (int i = 0; i < n; ++i)
        if (std::fabs(v[i] - med) <= k * sigma) {
            ks += v[i];
            ++kn;
        }
    mean = kn ? float(ks / kn) : med;
}

// Binned-coordinate affine (stars) to CFA coordinates: binned pixel X sits at CFA 2X + 0.5.
Affine toCfa(const Affine& m) {
    Affine r = m;
    r.c = 2.0 * m.c + 0.5 - 0.5 * (m.a + m.b);
    r.f = 2.0 * m.f + 0.5 - 0.5 * (m.d + m.e);
    return r;
}
}  // namespace

Result stack(const Config& cfg, std::uint32_t frameCount, const ReadRows& read, const Log& log) {
    const auto t0 = std::chrono::steady_clock::now();
    auto say = [&](const std::string& s) {
        if (log) log(s);
    };
    const std::uint32_t W = cfg.width, H = cfg.height, N = frameCount;
    if (!W || !H || (W & 1u) || (H & 1u)) throw std::runtime_error("astro_stack: bad size");
    if (N < 2 || N > 64) throw std::runtime_error("astro_stack: 2..64 frames");
    if (cfg.reference >= N) throw std::runtime_error("astro_stack: bad reference");
    if (!read) throw std::runtime_error("astro_stack: no frame source");
    const unsigned T = threadCount(cfg.threads);
    const std::size_t P = std::size_t(W) * H;
    const std::uint32_t W2 = W / 2, H2 = H / 2;
    const std::uint32_t strip = std::max(16u, cfg.stripRows & ~1u);
    auto blackAt = [&](int x, int y) { return cfg.black[(y & 1) * 2 + (x & 1)]; };
    Reader reader{read, W, H};
    std::vector<Rows> win(N);

    Result result;
    result.frames.resize(N);

    // ---- Pass 1 (strips): hot pixels. Each frame's residual against its same-colour neighbours; hot where the
    // temporal median of the residual is above the stacked frame's noise and the four adjacent pixels are dark
    // (a real point of light is spread over them by the lens).
    std::vector<std::uint8_t> isHot(P, 0);
    float noise = 0;
    {
        std::vector<float> rmed(P);
        // The pixel's temporal median code: the local level a spike is judged against.
        std::vector<std::uint16_t> vmed(P);
        std::vector<std::vector<float>> diffs(N);
        for (std::uint32_t y0 = 0; y0 < H; y0 += strip) {
            const std::uint32_t y1 = std::min(H, y0 + strip);
            for (std::uint32_t i = 0; i < N; ++i) {
                reader.fill(i, int(y0) - 2, int(y1) + 2, win[i]);
                for (std::uint32_t y = y0; y < y1; y += 16) {
                    const std::uint16_t* r = win[i].row(int(y), W);
                    for (std::uint32_t x = 0; x + 2 < W; x += 16) diffs[i].push_back(float(r[x + 2]) - float(r[x]));
                }
            }
            parallelRows(y1 - y0, T, [&](std::uint32_t a, std::uint32_t b) {
                float v[64];
                for (std::uint32_t y = y0 + a; y < y0 + b; ++y)
                    for (std::uint32_t x = 0; x < W; ++x) {
                        for (std::uint32_t i = 0; i < N; ++i) v[i] = residualAt(win[i], W, H, int(x), int(y));
                        sortSmall(v, int(N));
                        rmed[std::size_t(y) * W + x] = medianSorted(v, int(N));
                        for (std::uint32_t i = 0; i < N; ++i) v[i] = float(win[i].row(int(y), W)[x]);
                        sortSmall(v, int(N));
                        vmed[std::size_t(y) * W + x] = std::uint16_t(std::lround(medianSorted(v, int(N))));
                    }
            });
        }
        std::vector<float> noises;
        for (auto& d : diffs) noises.push_back(robustSigma(std::move(d)) / std::sqrt(2.0f));
        noise = medianOf(noises);
        const float thr = cfg.hotSigma * noise * 1.25f / std::sqrt(float(N));
        // A hot pixel adds a fixed amount of dark signal, so it shows on a dark sky or ground and vanishes into a lit
        // surface. Scene detail grows with the light instead: on lit edges and fine texture (the Dec 6 candle test) the
        // residual test alone took single colour sites out of real detail, leaving green / red dots. So the spike must
        // be a fair share of the local level, and nothing in a clipped area is touched.
        const float clipCode = 0.9f * cfg.white;
        auto spikeStandsOut = [&](std::size_t p, float m) {
            // The neighbours' level (code minus the spike): a saturated hot pixel on a dark sky is still a hot pixel.
            const float around = float(vmed[p]) - m;
            if (around >= clipCode) return false;
            const float level = std::max(0.0f, around - blackAt(int(p % W), int(p / W)));
            return m >= 0.25f * level;
        };
        // Isolation: a real point of light is spread over its adjacent pixels by the lens, a hot pixel is not. On the
        // X14U a hot pixel often leaks ~30% into one adjacent pixel (seen in the DCG and RAW10 darks and the Dec 6
        // candle test), so the test is on the second-brightest adjacent pixel, and the leak is taken as hot with it.
        for (std::uint32_t y = 0; y < H; ++y)
            for (std::uint32_t x = 0; x < W; ++x) {
                const std::size_t p = std::size_t(y) * W + x;
                const float m = rmed[p];
                if (m <= thr || !spikeStandsOut(p, m)) continue;
                float adj[4] = {x > 0 ? rmed[p - 1] : -INFINITY, x + 1 < W ? rmed[p + 1] : -INFINITY,
                                y > 0 ? rmed[p - W] : -INFINITY, y + 1 < H ? rmed[p + W] : -INFINITY};
                sortSmall(adj, 4);
                if (adj[2] >= 0.25f * m) continue;  // second brightest of the four
                isHot[p] = 1;
                ++result.hotPixels;
            }
        // The leaks: an adjacent pixel above the threshold next to a hot pixel, dimmer than it.
        std::vector<std::size_t> grow;
        for (std::uint32_t y = 0; y < H; ++y)
            for (std::uint32_t x = 0; x < W; ++x) {
                const std::size_t p = std::size_t(y) * W + x;
                if (isHot[p] || rmed[p] <= thr || !spikeStandsOut(p, rmed[p])) continue;
                const std::size_t nbs[4] = {x > 0 ? p - 1 : p, x + 1 < W ? p + 1 : p, y > 0 ? p - W : p,
                                            y + 1 < H ? p + W : p};
                for (std::size_t q : nbs)
                    if (q != p && isHot[q] && rmed[q] > rmed[p]) {
                        grow.push_back(p);
                        break;
                    }
            }
        for (std::size_t p : grow) isHot[p] = 1;
        result.hotPixels += std::uint32_t(grow.size());
        say(fmt("ASTRO_HOT frames=%u noise=%.2f hot=%u ppm=%.0f", N, double(noise), result.hotPixels,
                1e6 * double(result.hotPixels) / double(P)));
    }
    const float range = std::max(1.0f, cfg.white - 0.25f * (cfg.black[0] + cfg.black[1] + cfg.black[2] + cfg.black[3]));
    result.frameNoise = noise / range;

    // ---- Pass 2 (whole frames): stars on each frame's binned luma.
    std::vector<std::vector<Star>> stars(N);
    {
        Rows full;
        std::vector<float> luma(std::size_t(W2) * H2);
        const float b = 0.25f * (cfg.black[0] + cfg.black[1] + cfg.black[2] + cfg.black[3]);
        for (std::uint32_t i = 0; i < N; ++i) {
            reader.fill(i, 0, int(H), full);
            conceal(full, W, H, isHot, 0, int(H));
            for (std::uint32_t y = 0; y < H2; ++y) {
                const std::uint16_t* r0 = full.row(int(2 * y), W);
                const std::uint16_t* r1 = full.row(int(2 * y + 1), W);
                for (std::uint32_t x = 0; x < W2; ++x)
                    luma[std::size_t(y) * W2 + x] =
                        0.25f * (float(r0[2 * x]) + float(r0[2 * x + 1]) + float(r1[2 * x]) + float(r1[2 * x + 1])) - b;
            }
            stars[i] = detectStars(luma, W2, H2, cfg.maxStars);
            result.frames[i].stars = std::uint32_t(stars[i].size());
        }
    }

    // ---- Alignment: every frame's stars onto the reference's.
    std::vector<Affine> inv(N);  // reference CFA -> frame CFA
    const std::uint32_t ref = cfg.reference;
    for (std::uint32_t i = 0; i < N; ++i) {
        auto& rep = result.frames[i];
        if (i == ref) {
            rep.aligned = true;
            rep.inliers = rep.stars;
            continue;
        }
        Affine m;
        std::uint32_t inl = 0;
        float res = 0;
        rep.aligned = matchStars(stars[i], stars[ref], m, inl, res);
        rep.inliers = inl;
        rep.residualPx = 2.0f * res;
        if (rep.aligned) {
            rep.toReference = toCfa(m);
            inv[i] = rep.toReference.inverse();
            rep.rotationDeg = float(std::atan2(m.d, m.a) * 180.0 / 3.14159265358979323846);
            rep.shiftX = float(rep.toReference.c);
            rep.shiftY = float(rep.toReference.f);
        }
        say(fmt("ASTRO_ALIGN frame=%u stars=%u inliers=%u aligned=%d residualPx=%.2f rotDeg=%.3f shift=%.1f,%.1f", i,
                rep.stars, rep.inliers, rep.aligned ? 1 : 0, double(rep.residualPx), double(rep.rotationDeg),
                double(rep.shiftX), double(rep.shiftY)));
    }
    std::vector<std::uint32_t> skyFrames;
    for (std::uint32_t i = 0; i < N; ++i)
        if (result.frames[i].aligned) skyFrames.push_back(i);
    result.alignedFrames = std::uint32_t(skyFrames.size());

    // ---- Pass 3 (strips): both stacks with median / MAD rejection. The fixed stack reads each frame's own rows; the
    // aligned stack reads the rows each frame's transform maps this strip onto (plus the bilinear and conceal margin).
    std::vector<float> ground(P), sky(P);
    std::vector<float> lvG(std::size_t(W2) * H2, 0.0f), lvS(std::size_t(W2) * H2, 0.0f);
    const float k = cfg.clipSigma, floorSigma = 0.5f * noise;
    std::vector<Rows> skyWin(N);
    for (std::uint32_t y0 = 0; y0 < H; y0 += strip) {
        const std::uint32_t y1 = std::min(H, y0 + strip);
        for (std::uint32_t i = 0; i < N; ++i) {
            reader.fill(i, int(y0) - 2, int(y1) + 2, win[i]);
            conceal(win[i], W, H, isHot, int(y0), int(y1));
        }
        for (std::uint32_t i : skyFrames) {
            if (i == ref) continue;
            double lo = 1e30, hi = -1e30;
            for (const double cx : {0.0, double(W - 1)})
                for (const double cy : {double(y0), double(y1 - 1)}) {
                    double qx, qy;
                    inv[i].apply(cx, cy, qx, qy);
                    lo = std::min(lo, qy);
                    hi = std::max(hi, qy);
                }
            // +-4 rows: the bilinear pair on the colour plane, and the conceal margin.
            const int ya = int(std::floor(lo)) - 4, yb = int(std::ceil(hi)) + 5;
            if (yb <= 0 || ya >= int(H)) {
                skyWin[i] = Rows{};
                continue;
            }
            reader.fill(i, ya - 2, yb + 2, skyWin[i]);
            conceal(skyWin[i], W, H, isHot, ya, yb);
        }
        // Thread blocks are whole row pairs, so each binned spread cell is written by one thread.
        parallelRows((y1 - y0) / 2, T, [&](std::uint32_t a, std::uint32_t b) {
            float gv[64], sv[64];
            for (std::uint32_t y = y0 + 2 * a; y < y0 + 2 * b; ++y)
                for (std::uint32_t x = 0; x < W; ++x) {
                    const std::size_t p = std::size_t(y) * W + x;
                    const float bl = blackAt(int(x), int(y));
                    for (std::uint32_t i = 0; i < N; ++i) gv[i] = float(win[i].row(int(y), W)[x]) - bl;
                    int sn = 0;
                    for (std::uint32_t i : skyFrames) {
                        float s;
                        if (i == ref) s = float(win[i].row(int(y), W)[x]);
                        else if (!sampleWarped(skyWin[i], W, inv[i], int(x), int(y), s)) continue;
                        sv[sn++] = s - bl;
                    }
                    float gm, gvar, sm, svar;
                    clipStack(gv, int(N), k, floorSigma, gm, gvar);
                    clipStack(sv, sn, k, floorSigma, sm, svar);
                    ground[p] = gm;
                    sky[p] = sn ? sm : gm;
                    lvG[std::size_t(y / 2) * W2 + x / 2] += 0.25f * gvar;
                    lvS[std::size_t(y / 2) * W2 + x / 2] += 0.25f * std::min(svar, 1e30f);
                }
        });
    }
    result.bytesRead = reader.bytes;
    std::vector<Rows>().swap(win);
    std::vector<Rows>().swap(skyWin);
    std::vector<std::uint8_t>().swap(isHot);

    // ---- Sky mask (binned resolution).
    std::vector<float> Ls0(std::size_t(W2) * H2), Lg0(std::size_t(W2) * H2);
    for (std::uint32_t y = 0; y < H2; ++y)
        for (std::uint32_t x = 0; x < W2; ++x) {
            const std::size_t i = std::size_t(2 * y) * W + 2 * x;
            Ls0[std::size_t(y) * W2 + x] = 0.25f * (sky[i] + sky[i + 1] + sky[i + W] + sky[i + W + 1]);
            Lg0[std::size_t(y) * W2 + x] = 0.25f * (ground[i] + ground[i + 1] + ground[i + W] + ground[i + W + 1]);
        }
    std::vector<float> mask(std::size_t(W2) * H2, 0.0f);
    std::vector<Star> skyStars;
    if (skyFrames.size() >= 2) {
        // 1) Prior: stars that follow the sky's motion in most aligned frames (lamps on the ground don't).
        const auto& rs = stars[ref];
        std::vector<std::uint32_t> votes(rs.size(), 0);
        for (std::uint32_t i : skyFrames) {
            if (i == ref) continue;
            const Affine& m = result.frames[i].toReference;
            std::vector<Star> moved;
            moved.reserve(stars[i].size());
            for (const auto& s : stars[i]) {
                double x, y;
                m.apply(2.0 * s.x + 0.5, 2.0 * s.y + 0.5, x, y);
                moved.push_back({float((x - 0.5) * 0.5), float((y - 0.5) * 0.5), s.flux});
            }
            for (std::size_t j = 0; j < rs.size(); ++j)
                for (const auto& q : moved)
                    if (std::hypot(q.x - rs[j].x, q.y - rs[j].y) < 1.5f) {
                        ++votes[j];
                        break;
                    }
        }
        const float need = 0.6f * float(skyFrames.size() - 1);
        for (std::size_t j = 0; j < rs.size(); ++j)
            if (float(votes[j]) >= need) skyStars.push_back(rs[j]);
        result.skyStars = std::uint32_t(skyStars.size());

        constexpr std::uint32_t kGrid = 8;  // prior at 1/8 of the binned size
        const std::uint32_t gw = std::max(1u, W2 / kGrid), gh = std::max(1u, H2 / kGrid);
        std::vector<float> dens(std::size_t(gw) * gh, 0.0f);
        for (const auto& s : skyStars) {
            const std::uint32_t gx = std::min(gw - 1, std::uint32_t(s.x / float(kGrid)));
            const std::uint32_t gy = std::min(gh - 1, std::uint32_t(s.y / float(kGrid)));
            dens[std::size_t(gy) * gw + gx] = 1.0f;
        }
        const int r = 8;  // ~60 binned px: the gap between stars in a sparse sky
        dens = discFilter(dens, gw, gh, r, true);
        dens = discClose(dens, gw, gh, 2 * r);
        gaussianBlur(dens, gw, gh, float(r) / 2.0f, 1);
        const auto prior = resize(dens, gw, gh, W2, H2);

        // 2) Which stack holds still (spread before rejection, so a passing star still counts).
        gaussianBlur(lvS, W2, H2, 3.0f, T);
        gaussianBlur(lvG, W2, H2, 3.0f, T);
        std::vector<float> coarse(mask.size());
        for (std::size_t i = 0; i < mask.size(); ++i) {
            // The prior only says "stars nearby"; it is dilated to bridge the gaps between them, so it is held to
            // 5..95% and a clear verdict from the spreads (texture smeared by the alignment) overrides it.
            const float pr = std::clamp(prior[i], 0.05f, 0.95f);
            const float ratio = std::log((lvG[i] + 1e-6f) / (lvS[i] + 1e-6f));
            const float logit = 2.0f * std::log(pr / (1.0f - pr)) + 3.0f * std::clamp(ratio, -10.0f, 10.0f);
            coarse[i] = 1.0f / (1.0f + std::exp(-logit));
        }
        // 3) Follow the silhouettes of the ground stack (guided filter on its square-root luma).
        std::vector<float> sorted;
        for (std::size_t i = 0; i < Lg0.size(); i += 7) sorted.push_back(Lg0[i]);
        const std::size_t q = std::min(sorted.size() - 1, std::size_t(0.995 * double(sorted.size())));
        std::nth_element(sorted.begin(), sorted.begin() + std::ptrdiff_t(q), sorted.end());
        const float top = std::max(sorted[q], 1e-3f);
        std::vector<float> G(Lg0.size());
        for (std::size_t i = 0; i < G.size(); ++i) G[i] = std::sqrt(std::clamp(Lg0[i] / top, 0.0f, 1.0f));
        mask = guidedFilter(G, coarse, W2, H2, 12, 1e-3f, T);
        for (auto& m : mask) m = std::clamp(m, 0.0f, 1.0f);

        // 4) Ghosts: where the stacks disagree beyond the noise, something on the ground moved against the stars:
        //    the fixed stack, except at the sky's own stars (which the fixed stack loses).
        auto Ls = Ls0, Lg = Lg0;
        gaussianBlur(Ls, W2, H2, 1.5f, T);
        gaussianBlur(Lg, W2, H2, 1.5f, T);
        std::vector<float> dd(Ls.size());
        std::vector<float> sample;
        for (std::size_t i = 0; i < dd.size(); ++i) {
            dd[i] = Lg[i] - Ls[i];
            if (i % 5 == 0) sample.push_back(dd[i]);
        }
        const float nsig = std::max(robustSigma(sample), 1e-6f);
        std::vector<float> starmask(dd.size(), 0.0f);
        for (const auto& s : skyStars)
            for (int dy = -6; dy <= 6; ++dy)
                for (int dx = -6; dx <= 6; ++dx) {
                    if (dx * dx + dy * dy > 36) continue;
                    const int xx = int(std::lround(s.x)) + dx, yy = int(std::lround(s.y)) + dy;
                    if (xx >= 0 && yy >= 0 && xx < int(W2) && yy < int(H2)) starmask[std::size_t(yy) * W2 + std::size_t(xx)] = 1;
                }
        auto smooth4 = Ls0;
        gaussianBlur(smooth4, W2, H2, 4.0f, T);
        for (std::size_t i = 0; i < dd.size(); ++i)
            if (Ls0[i] - smooth4[i] > 6.0f * nsig) starmask[i] = 1;
        starmask = maxFilter(starmask, W2, H2, 2);
        std::vector<float> ghost(dd.size());
        for (std::size_t i = 0; i < dd.size(); ++i)
            ghost[i] = std::clamp((std::fabs(dd[i]) / nsig - 4.0f) / 4.0f, 0.0f, 1.0f) * (1.0f - starmask[i]);
        ghost = maxFilter(ghost, W2, H2, 2);
        gaussianBlur(ghost, W2, H2, 3.0f, T);
        double skySum = 0;
        for (std::size_t i = 0; i < mask.size(); ++i) {
            mask[i] = std::clamp(mask[i] * (1.0f - ghost[i]), 0.0f, 1.0f);
            skySum += mask[i];
        }
        result.skyFraction = float(skySum / double(mask.size()));
    }
    if (cfg.forceMask >= 0) std::fill(mask.begin(), mask.end(), float(cfg.forceMask));
    say(fmt("ASTRO_MASK skyStars=%u skyFraction=%.2f alignedFrames=%u", result.skyStars, double(result.skyFraction),
            result.alignedFrames));

    // ---- Blend and widen to the output codes.
    result.cfa.resize(P);
    parallelRows(H, T, [&](std::uint32_t y0, std::uint32_t y1) {
        for (std::uint32_t y = y0; y < y1; ++y)
            for (std::uint32_t x = 0; x < W; ++x) {
                const std::size_t p = std::size_t(y) * W + x;
                const float m = mask[std::size_t(std::min(y / 2, H2 - 1)) * W2 + std::min(x / 2, W2 - 1)];
                const float v = m * sky[p] + (1.0f - m) * ground[p] + blackAt(int(x), int(y));
                result.cfa[p] = std::uint16_t(std::clamp(std::lround(v * cfg.outputScale), 0L, 65535L));
            }
    });
    std::vector<float> skyLevels;
    for (std::size_t i = 0; i < mask.size(); i += 3)
        if (mask[i] > 0.9f) skyLevels.push_back(Ls0[i]);
    if (!skyLevels.empty()) result.skyBackground = medianOf(skyLevels) / range;
    result.totalMs = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
    say(fmt("ASTRO_DONE frames=%u aligned=%u hot=%u skyFraction=%.2f skyBackground=%.4f noise=%.5f readMB=%.0f "
            "totalMs=%.0f",
            N, result.alignedFrames, result.hotPixels, double(result.skyFraction), double(result.skyBackground),
            double(result.frameNoise), double(result.bytesRead) / 1048576.0, result.totalMs));
    return result;
}

}  // namespace rawr::astro_stack
