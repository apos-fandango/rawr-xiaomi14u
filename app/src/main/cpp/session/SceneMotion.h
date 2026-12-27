#pragma once
// X14U movement-aware shutter (Dec 25, user): BALANCE > Motion. A 320-wide brightness picture of the viewfinder
// (monitoring/MotionLuma) is compared with the one ~100 ms before it: the phone's own movement (shift, roll, zoom) is
// fitted out, held to what the gyro allows, and what still moved is the subject. MotionShutter turns its speed into up
// to two stops of faster shutter. Pure code, no Android: tests/native/scene_motion_test.cpp.
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <utility>
#include <vector>

namespace rawrcam::session {

// How far the phone has turned so far (gyro, radians about its two picture axes) and what a radian is in 320-wide
// pixels (focal length / picture width x 320). known = false: no gyro; the picture alone decides.
struct PhoneTurn {
    bool known = false;
    double x = 0.0, y = 0.0;
    float pixelsPerRadian = 0.0f;
};

struct MotionReading {
    std::uint64_t seq = 0;    // 0: nothing measured yet
    bool valid = false;       // false: the phone itself moved too fast (or nothing to compare)
    bool framing = false;     // the phone is being turned or carried (label; the bar for movement rises with it)
    float speed = 0.0f;       // picture widths per second of what moves; 0 = still
    int tiles = 0;            // moving tiles
    int textured = 0;         // tiles with enough detail to judge
    float shakePx = 0.0f;     // the phone's own shift between the two pictures (320-wide pixels)
    float noise = 0.0f;       // typical matching error (8-bit levels)
    float turnPx = 0.0f;      // how far the gyro says the phone turned the picture
    float barPx = 0.0f;       // what a tile had to move by itself to count
    int under = 0;            // tiles that moved, but less than that
    float underPx = 0.0f;     // the most any of them moved
    std::int64_t timestampNs = 0;
};

class SceneMotion {
   public:
    static constexpr int kWidth = 320, kTile = 20, kSearch = 6, kBox = 7, kCoarse = 4, kCoarseSearch = 7;
    static constexpr std::int64_t kMinStepNs = 25'000'000;       // every viewfinder frame at 30 fps
    // Compared with the picture about this old, in turns: the near one follows quick things, the far one shows slow ones.
    static constexpr std::int64_t kBaselineNs = 66'000'000, kSlowBaselineNs = 133'000'000;
    static constexpr std::int64_t kMaxBaselineNs = 220'000'000;
    static constexpr float kMinTexture = 2.0f;   // mean detail (levels) a tile needs
    static constexpr float kDetailOverError = 1.8f;  // and this many times the typical matching error
    static constexpr float kMinShift = 0.8f;     // pixels against the phone's movement
    static constexpr int kMinCluster = 2;        // touching tiles
    // The picture may shift by the phone's turn (less with OIS), a quarter more, and this much for hands that also
    // move sideways; anything past that is the subject filling the view, not the phone.
    static constexpr float kTurnMargin = 1.25f, kSidewaysPx = 1.2f;
    // ... unless this share of all tiles moves together: then the phone itself is carried along.
    static constexpr float kCarriedShare = 0.4f;
    // When the phone turns or is carried, near things slide past far ones by up to about this share of its own shift: what
    // moves must beat that. (Dec 25: ignoring everything past ~4 degrees a second left it blind 65 % of the time in the
    // user's hands, 94 % while trying 50 MP: missed movement and long delays.)
    static constexpr float kParallaxShare = 0.45f;
    static constexpr float kSettleS = 0.25f;
    // Framing: turning faster than hands sway, or a quick shift the turn doesn't explain.
    static constexpr float kFramingRadPerS = 0.14f, kCarriedPxPerS = 35.0f, kFramingPxPerS = 60.0f;
    // A followed subject stays put in the picture while everything else shifts at least this much.
    static constexpr float kFollowPx = 4.0f;
    static constexpr int kFollowCluster = 4;  // touching tiles, while framing

    void reset() { *this = SceneMotion{}; }

    // One luma plane; zoom >= 1: only the centre 1/zoom of the picture counts (digital zoom).
    // boostEv: how much darker than the exposure shown this frame was taken (digital gain makes up the rest). Without it
    // a raised shutter past the highest analog ISO darkens the picture and hides the very subject that raised it.
    // Returns true when a new reading was made.
    bool offer(const std::uint8_t* luma, int width, int height, int stride, std::int64_t timestampNs, float zoom = 1.0f,
               const PhoneTurn& turn = {}, float boostEv = 0.0f) {
        if (!luma || width < kWidth || height < 120 || stride < width) return false;
        if (count_ > 0 && timestampNs > lastNs_ && timestampNs - lastNs_ < kMinStepNs) return false;
        const int step = std::max(1, (width + kWidth / 2) / kWidth);
        const int w = width / step, h = height / step;
        if (w != w_ || h != h_ || timestampNs <= lastNs_) {
            count_ = 0;
            w_ = w;
            h_ = h;
        }
        lastNs_ = timestampNs;
        Picture& now = ring_[next_];
        prepare(luma, stride, step, boostEv, now);
        now.timestampNs = timestampNs;
        now.turn = turn;
        const Picture* ref = nullptr;
        slowTurn_ = !slowTurn_;
        const std::int64_t baseline = slowTurn_ ? kSlowBaselineNs : kBaselineNs;
        for (int i = 1; i <= std::min<int>(count_, int(ring_.size()) - 1); ++i) {
            const Picture& p = ring_[(next_ + ring_.size() - std::size_t(i)) % ring_.size()];
            const std::int64_t age = timestampNs - p.timestampNs;
            if (age > kMaxBaselineNs) break;
            ref = &p;
            if (age >= baseline - 10'000'000) break;
        }
        next_ = (next_ + 1) % ring_.size();
        count_ = std::min<int>(count_ + 1, int(ring_.size()));
        if (!ref) return false;
        compare(*ref, now, zoom);
        return true;
    }
    [[nodiscard]] const MotionReading& last() const noexcept { return last_; }

   private:
    struct Picture {
        std::vector<std::uint8_t> detail;  // 128 + (luma - local mean): light changes and lamp banding drop out
        std::vector<std::uint8_t> coarse;
        std::int64_t timestampNs = 0;
        PhoneTurn turn;
    };
    struct Tile {
        int cx = 0, cy = 0;
        bool textured = false, sharp = false, lost = false, moving = false;
        float dx = 0, dy = 0;  // best match, pixels
        float best = 0;        // its error per pixel
        float energy = 0;      // its detail (mean distance from the local mean)
        std::array<float, (2 * kSearch + 1) * (2 * kSearch + 1)> cost{};
    };

    static void highPass(const std::vector<std::uint8_t>& in, int w, int h, int radius, std::vector<std::uint8_t>& out,
                         std::vector<std::uint32_t>& integral) {
        const std::size_t iw = std::size_t(w) + 1;
        integral.assign(iw * (std::size_t(h) + 1), 0);
        for (int y = 0; y < h; ++y) {
            std::uint32_t row = 0;
            for (int x = 0; x < w; ++x) {
                row += in[std::size_t(y) * w + x];
                integral[std::size_t(y + 1) * iw + x + 1] = integral[std::size_t(y) * iw + x + 1] + row;
            }
        }
        out.resize(std::size_t(w) * h);
        for (int y = 0; y < h; ++y) {
            const int y0 = std::max(0, y - radius), y1 = std::min(h, y + radius + 1);
            for (int x = 0; x < w; ++x) {
                const int x0 = std::max(0, x - radius), x1 = std::min(w, x + radius + 1);
                const std::uint32_t sum = integral[std::size_t(y1) * iw + x1] - integral[std::size_t(y0) * iw + x1] -
                                          integral[std::size_t(y1) * iw + x0] + integral[std::size_t(y0) * iw + x0];
                const int mean = int(sum / std::uint32_t((y1 - y0) * (x1 - x0)));
                out[std::size_t(y) * w + x] = std::uint8_t(std::clamp(128 + int(in[std::size_t(y) * w + x]) - mean, 0, 255));
            }
        }
    }

    void prepare(const std::uint8_t* luma, int stride, int step, float boostEv, Picture& p) {
        small_.resize(std::size_t(w_) * h_);
        const float boost = std::exp2(std::clamp(boostEv, 0.0f, 6.0f) / 2.2f);  // the levels are light to the power 1 / 2.2
        for (int y = 0; y < h_; ++y)
            for (int x = 0; x < w_; ++x) small_[std::size_t(y) * w_ + x] = luma[std::size_t(y * step) * stride + x * step];
        if (boost > 1.02f)
            for (std::uint8_t& v : small_) v = std::uint8_t(std::min(255.0f, float(v) * boost + 0.5f));
        // A light 1-2-1 blur each way: less noise, and matches stay smooth between whole pixels.
        smooth_ = small_;
        for (int y = 1; y + 1 < h_; ++y) {
            const std::uint8_t* a = &small_[std::size_t(y - 1) * w_];
            const std::uint8_t* b = a + w_;
            const std::uint8_t* c = b + w_;
            std::uint8_t* o = &smooth_[std::size_t(y) * w_];
            for (int x = 1; x + 1 < w_; ++x)
                o[x] = std::uint8_t((a[x - 1] + 2 * a[x] + a[x + 1] + 2 * (b[x - 1] + 2 * b[x] + b[x + 1]) + c[x - 1] + 2 * c[x] +
                                     c[x + 1] + 8) >> 4);
        }
        highPass(smooth_, w_, h_, kBox, p.detail, integral_);
        const int cw = w_ / kCoarse, ch = h_ / kCoarse;
        coarse_.resize(std::size_t(cw) * ch);
        for (int y = 0; y < ch; ++y)
            for (int x = 0; x < cw; ++x) {
                int sum = 0;
                for (int j = 0; j < kCoarse; ++j)
                    for (int i = 0; i < kCoarse; ++i) sum += smooth_[std::size_t(y * kCoarse + j) * w_ + x * kCoarse + i];
                coarse_[std::size_t(y) * cw + x] = std::uint8_t(sum / (kCoarse * kCoarse));
            }
        highPass(coarse_, cw, ch, 5, p.coarse, integral_);
    }

    static std::uint32_t sad(const std::uint8_t* a, const std::uint8_t* b, int stride, int w, int h) noexcept {
        std::uint32_t total = 0;
        for (int y = 0; y < h; ++y, a += stride, b += stride) {
            std::uint32_t row = 0;
            for (int x = 0; x < w; ++x) row += std::uint32_t(a[x] > b[x] ? a[x] - b[x] : b[x] - a[x]);
            total += row;
        }
        return total;
    }

    static float median(std::vector<float>& v) {
        if (v.empty()) return 0.0f;
        const auto mid = v.begin() + std::ptrdiff_t(v.size() / 2);
        std::nth_element(v.begin(), mid, v.end());
        return *mid;
    }

    // now(x) matches ref(x - d): d is how far things moved, in pixels.
    void compare(const Picture& ref, const Picture& now, float zoom) {
        MotionReading r;
        r.seq = last_.seq + 1;
        r.timestampNs = now.timestampNs;
        const float dt = float(double(now.timestampNs - ref.timestampNs) * 1e-9);
        // The most the phone can have shifted the picture (< 0: not known).
        phoneMaxPx_ = -1.0f;
        if (ref.turn.known && now.turn.known && now.turn.pixelsPerRadian > 0.0f)
            phoneMaxPx_ = float(std::hypot(now.turn.x - ref.turn.x, now.turn.y - ref.turn.y)) * now.turn.pixelsPerRadian * kTurnMargin +
                          kSidewaysPx;
        // The phone's rough shift, on the quarter-size pictures.
        const int cw = w_ / kCoarse, ch = h_ / kCoarse, m = kCoarseSearch;
        std::uint32_t best = ~0u;
        int gx = 0, gy = 0;
        for (int dy = -m; dy <= m; ++dy)
            for (int dx = -m; dx <= m; ++dx) {
                // A hair in favour of small shifts, so a blank picture reads as still.
                const std::uint32_t s = sad(&now.coarse[std::size_t(m) * cw + m], &ref.coarse[std::size_t(m - dy) * cw + (m - dx)],
                                            cw, cw - 2 * m, ch - 2 * m) + std::uint32_t(8 * (std::abs(dx) + std::abs(dy)));
                if (s < best) {
                    best = s;
                    gx = dx;
                    gy = dy;
                }
            }
        // Swinging round: at the end of the search, or the two pictures share little.
        std::uint32_t detail = 0;
        for (int y = m; y < ch - m; ++y)
            for (int x = m; x < cw - m; ++x) detail += std::uint32_t(std::abs(int(now.coarse[std::size_t(y) * cw + x]) - 128));
        const float area = float((cw - 2 * m) * (ch - 2 * m));
        const bool unlike = float(best) > 0.7f * float(detail) + 1.5f * area;
        const bool swung = phoneMaxPx_ > float(kCoarse * m) * kTurnMargin;
        const bool phoneMayTurn = phoneMaxPx_ < 0.0f || phoneMaxPx_ > float(kCoarse * (m - 1));
        const bool whip = swung || (phoneMayTurn && (std::abs(gx) == m || std::abs(gy) == m || unlike));
        gx *= kCoarse;
        gy *= kCoarse;
        r.shakePx = std::hypot(float(gx), float(gy));
        if (whip) {
            last_ = r;
            return;
        }
        // Each tile's own shift, around it.
        const int reachX = kSearch + std::abs(gx), reachY = kSearch + std::abs(gy);
        const int cols = std::max(0, (w_ - 2 * reachX) / kTile), rows = std::max(0, (h_ - 2 * reachY) / kTile);
        const int left = (w_ - cols * kTile) / 2, top = (h_ - rows * kTile) / 2;
        tiles_.assign(std::size_t(cols) * rows, Tile{});
        constexpr int kSide = 2 * kSearch + 1;
        const float perPixel = 1.0f / float(kTile * kTile);
        const float half = 0.5f / std::max(1.0f, zoom);
        errors_.clear();
        for (int row = 0; row < rows; ++row)
            for (int col = 0; col < cols; ++col) {
                Tile& t = tiles_[std::size_t(row) * cols + col];
                const int x0 = left + col * kTile, y0 = top + row * kTile;
                t.cx = x0 + kTile / 2;
                t.cy = y0 + kTile / 2;
                const std::uint8_t* a = &now.detail[std::size_t(y0) * w_ + x0];
                std::uint32_t energy = 0;
                for (int y = 0; y < kTile; ++y)
                    for (int x = 0; x < kTile; ++x) energy += std::uint32_t(std::abs(int(a[std::size_t(y) * w_ + x]) - 128));
                t.energy = float(energy) * perPixel;
                if (t.energy < kMinTexture) continue;
                t.textured = true;
                int bx = 0, by = 0;
                float low = 1e9f;
                for (int dy = -kSearch; dy <= kSearch; ++dy)
                    for (int dx = -kSearch; dx <= kSearch; ++dx) {
                        const float c = perPixel * float(sad(a, &ref.detail[std::size_t(y0 - gy - dy) * w_ + (x0 - gx - dx)], w_, kTile, kTile));
                        t.cost[std::size_t(dy + kSearch) * kSide + (dx + kSearch)] = c;
                        if (c < low) {
                            low = c;
                            bx = dx;
                            by = dy;
                        }
                    }
                t.best = low;
                errors_.push_back(low);
                float sx = float(bx), sy = float(by);
                t.sharp = std::abs(bx) < kSearch && std::abs(by) < kSearch;
                if (t.sharp) {
                    const auto at = [&](int x, int y) { return t.cost[std::size_t(y + kSearch) * kSide + (x + kSearch)]; };
                    const float lx = at(bx - 1, by), hx = at(bx + 1, by), ly = at(bx, by - 1), hy = at(bx, by + 1);
                    // V-shaped error valleys: the straight-line vertex, not the parabola's.
                    const float vx = std::max(lx, hx) - low, vy = std::max(ly, hy) - low;
                    if (vx > 1e-4f) sx += 0.5f * (lx - hx) / vx;
                    if (vy > 1e-4f) sy += 0.5f * (ly - hy) / vy;
                    // An edge fixes the shift across it only: such a tile must not steer the fit.
                    t.sharp = vx > 0.4f && vy > 0.4f;
                }
                t.dx = sx;
                t.dy = sy;
            }
        r.textured = int(errors_.size());
        if (r.textured < 2) {
            // Nothing to follow (a blank wall, black): still.
            r.valid = true;
            last_ = r;
            return;
        }
        r.noise = median(errors_);
        fitPhone();
        const float fitX = float(gx) + fit_[0], fitY = float(gy) + fit_[1], shift = std::hypot(fitX, fitY);
        if (phoneMaxPx_ >= 0.0f && shift > phoneMaxPx_) {
            int together = 0;
            for (const Tile& t : tiles_)
                if (t.textured && acrossEdge(now, t, t.dx - shiftX(t), t.dy - shiftY(t)) < kMinShift) ++together;
            if (float(together) < kCarriedShare * float(tiles_.size())) {
                // The subject carried the match along: the phone moved less than that.
                const float k = phoneMaxPx_ / shift;
                fit_ = {fitX * k - float(gx), fitY * k - float(gy), 0.0f, 0.0f};
            }
        }
        const float phonePx = std::hypot(float(gx) + fit_[0], float(gy) + fit_[1]);
        const float turnPx = r.turnPx = phoneMaxPx_ >= 0.0f ? (phoneMaxPx_ - kSidewaysPx) / kTurnMargin : 0.0f;
        r.framing = phoneMaxPx_ >= 0.0f ? turnPx > kFramingRadPerS * dt * now.turn.pixelsPerRadian ||
                                              phonePx - turnPx * kTurnMargin > kCarriedPxPerS * dt
                                        : phonePx > kFramingPxPerS * dt;
        // Hands that turn also shift sideways, and go on a little after the turn: the bar comes down over kSettleS.
        turning_ = std::max(turnPx / std::max(dt, 1e-3f), turning_ * std::exp(-float(double(now.timestampNs - barNs_) * 1e-9) / kSettleS));
        barNs_ = now.timestampNs;
        const float need = r.barPx = kMinShift + kParallaxShare * std::max(phonePx, turning_ * dt);
        const float limit = std::max(0.7f, 0.45f * r.noise);
        for (Tile& t : tiles_) {
            // Detail barely above the matching error (fine cloth, a mesh) shimmers rather than moves.
            if (!t.textured || t.energy < kDetailOverError * r.noise) continue;
            if (std::abs(float(t.cx) / float(w_) - 0.5f) > half || std::abs(float(t.cy) / float(h_) - 0.5f) > half) continue;
            const float px = shiftX(t), py = shiftY(t);
            if (r.framing && phonePx >= kFollowPx && followed(ref, now, t, float(gx) + px, float(gy) + py, r.noise)) {
                t.moving = true;
                t.dx = -float(gx);
                t.dy = -float(gy);
                continue;
            }
            const float off = std::hypot(t.dx - px, t.dy - py);
            // Between whole pixels a sharp texture never matches a whole-pixel shift: judge both places at their exact
            // position (the picture's own smoothing makes the straight interpolation good enough).
            const float there = exactCost(ref, now, t, float(gx) + px, float(gy) + py);
            const float here = std::min(there, std::min(t.best, exactCost(ref, now, t, float(gx) + t.dx, float(gy) + t.dy)));
            // Lost: it looks like nothing near its old place (fast, or uncovered).
            t.lost = here > 3.0f * r.noise + 4.0f && here > 0.75f * t.energy;
            t.moving = t.lost && !r.framing;
            if (t.lost || off < kMinShift || there - here <= limit) continue;
            if (off < need) {
                ++r.under;
                r.underPx = std::max(r.underPx, off);
                continue;
            }
            // A long straight edge fits anywhere along itself: only its shift across counts.
            if (acrossEdge(now, t, t.dx - px, t.dy - py) < need) continue;
            // And nothing close to the expected place may fit either (half a pixel of error in the phone's movement).
            float close = there;
            for (const auto& [ox, oy] : {std::pair{0.6f, 0.0f}, std::pair{-0.6f, 0.0f}, std::pair{0.0f, 0.6f}, std::pair{0.0f, -0.6f}})
                close = std::min(close, exactCost(ref, now, t, float(gx) + px + ox, float(gy) + py + oy));
            t.moving = close - here > 0.6f * limit && close > 1.35f * here && close > 0.15f * t.energy;
        }
        // Touching tiles only; a lone one is noise or a glint.
        speeds_.clear();
        for (int row = 0; row < rows; ++row)
            for (int col = 0; col < cols; ++col) {
                const Tile& t = tiles_[std::size_t(row) * cols + col];
                if (!t.moving) continue;
                int near = 1;
                for (int j = std::max(0, row - 1); j <= std::min(rows - 1, row + 1); ++j)
                    for (int i = std::max(0, col - 1); i <= std::min(cols - 1, col + 1); ++i)
                        if ((i != col || j != row) && tiles_[std::size_t(j) * cols + i].moving) ++near;
                if (near < (r.framing ? kFollowCluster : kMinCluster)) continue;
                speeds_.push_back(t.lost ? float(kSearch) + 2.0f : std::hypot(t.dx - shiftX(t), t.dy - shiftY(t)));
            }
        r.valid = true;
        r.tiles = int(speeds_.size());
        r.shakePx = phonePx;
        if (!speeds_.empty()) {
            const auto at = speeds_.begin() + std::ptrdiff_t(speeds_.size() * 7 / 10);
            std::nth_element(speeds_.begin(), at, speeds_.end());
            r.speed = *at / float(w_) / std::max(dt, 1e-3f);
        }
        last_ = r;
    }

    // Shift + roll + zoom of the phone from the tiles that fix both directions; outliers (the subject) fade out.
    // fit_: shift x, y at the centre, zoom, roll (per pixel from the centre).
    void fitPhone() {
        fit_ = {};
        xs_.clear();
        ys_.clear();
        for (const Tile& t : tiles_)
            if (t.textured && t.sharp) {
                xs_.push_back(t.dx);
                ys_.push_back(t.dy);
            }
        const std::size_t n = xs_.size();
        if (n == 0) return;
        fit_[0] = median(xs_);
        fit_[1] = median(ys_);
        if (n < 10) return;
        for (int pass = 0; pass < 8; ++pass) {
            // x: a + z u - r v;  y: b + z v + r u
            double A[4][5] = {};
            for (const Tile& t : tiles_) {
                if (!t.textured || !t.sharp) continue;
                const double u = double(t.cx) - w_ * 0.5, v = double(t.cy) - h_ * 0.5;
                const double e = std::hypot(double(t.dx - shiftX(t)), double(t.dy - shiftY(t)));
                const double k = e / 0.6, weight = 1.0 / ((1.0 + k * k) * (1.0 + k * k));
                const double rowX[4] = {1, 0, u, -v}, rowY[4] = {0, 1, v, u};
                for (int i = 0; i < 4; ++i) {
                    for (int j = 0; j < 4; ++j) A[i][j] += weight * (rowX[i] * rowX[j] + rowY[i] * rowY[j]);
                    A[i][4] += weight * (rowX[i] * double(t.dx) + rowY[i] * double(t.dy));
                }
            }
            // Hands barely roll or zoom in 100 ms: a gentle pull to none keeps a lopsided set of tiles from bending it.
            A[2][2] += 4.0e3;
            A[3][3] += 4.0e3;
            bool ok = true;
            for (int i = 0; i < 4 && ok; ++i) {
                int pivot = i;
                for (int j = i + 1; j < 4; ++j)
                    if (std::abs(A[j][i]) > std::abs(A[pivot][i])) pivot = j;
                if (std::abs(A[pivot][i]) < 1e-9) ok = false;
                for (int k = 0; k < 5; ++k) std::swap(A[i][k], A[pivot][k]);
                for (int j = 0; ok && j < 4; ++j) {
                    if (j == i) continue;
                    const double f = A[j][i] / A[i][i];
                    for (int k = i; k < 5; ++k) A[j][k] -= f * A[i][k];
                }
            }
            if (!ok) return;
            for (int i = 0; i < 4; ++i) fit_[std::size_t(i)] = float(A[i][4] / A[i][i]);
        }
    }
    [[nodiscard]] float shiftX(const Tile& t) const noexcept {
        return fit_[0] + fit_[2] * (float(t.cx) - w_ * 0.5f) - fit_[3] * (float(t.cy) - h_ * 0.5f);
    }
    [[nodiscard]] float shiftY(const Tile& t) const noexcept {
        return fit_[1] + fit_[2] * (float(t.cy) - h_ * 0.5f) + fit_[3] * (float(t.cx) - w_ * 0.5f);
    }
    // While the phone shifts the picture by (dx, dy): this tile hardly moved in it.
    [[nodiscard]] bool followed(const Picture& ref, const Picture& now, const Tile& t, float dx, float dy, float noise) const noexcept {
        if (acrossEdge(now, t, dx, dy) < 0.75f * kFollowPx) return false;
        const float sx = float(t.cx - kTile / 2) - dx, sy = float(t.cy - kTile / 2) - dy;
        if (sx < 0 || sy < 0 || sx + kTile + 2 > float(w_) || sy + kTile + 2 > float(h_)) return false;
        const float gone = exactCost(ref, now, t, dx, dy);
        float stays = 1e9f;
        for (const auto& [x, y] : {std::pair{0.0f, 0.0f}, std::pair{1.0f, 0.0f}, std::pair{-1.0f, 0.0f}, std::pair{0.0f, 1.0f}, std::pair{0.0f, -1.0f}})
            stays = std::min(stays, exactCost(ref, now, t, x, y));
        return stays < 0.5f * gone && stays < 0.5f * t.energy && gone > 0.5f * t.energy && gone - stays > std::max(0.7f, 0.45f * noise);
    }

    // The length of a shift, or only its part across the edge when the tile holds a single straight one.
    [[nodiscard]] float acrossEdge(const Picture& now, const Tile& t, float dx, float dy) const noexcept {
        double xx = 0, yy = 0, xy = 0;
        for (int y = 1; y + 1 < kTile; ++y) {
            const std::uint8_t* p = &now.detail[std::size_t(t.cy - kTile / 2 + y) * w_ + (t.cx - kTile / 2)];
            for (int x = 1; x + 1 < kTile; ++x) {
                const double gx = double(int(p[x + 1]) - int(p[x - 1])), gy = double(int(p[x + w_]) - int(p[x - w_]));
                xx += gx * gx;
                yy += gy * gy;
                xy += gx * gy;
            }
        }
        const double mean = 0.5 * (xx + yy), spread = std::sqrt(0.25 * (xx - yy) * (xx - yy) + xy * xy);
        if (mean - spread > 0.12 * (mean + spread)) return std::hypot(dx, dy);
        const double angle = 0.5 * std::atan2(2.0 * xy, xx - yy);  // of the gradient: across the edge
        return float(std::abs(double(dx) * std::cos(angle) + double(dy) * std::sin(angle)));
    }

    // The tile's error per pixel against the older picture at a shift between pixels.
    [[nodiscard]] float exactCost(const Picture& ref, const Picture& now, const Tile& t, float dx, float dy) const noexcept {
        const float sx = float(t.cx - kTile / 2) - dx, sy = float(t.cy - kTile / 2) - dy;
        const int x0 = int(std::floor(sx)), y0 = int(std::floor(sy));
        if (x0 < 0 || y0 < 0 || x0 + kTile + 1 > w_ || y0 + kTile + 1 > h_) return t.best;
        const int u = int(std::lround((sx - float(x0)) * 16.0f)), v = int(std::lround((sy - float(y0)) * 16.0f));
        const int a = (16 - u) * (16 - v), b = u * (16 - v), c = (16 - u) * v, d = u * v;
        std::uint32_t total = 0;
        for (int y = 0; y < kTile; ++y) {
            const std::uint8_t* n = &now.detail[std::size_t(t.cy - kTile / 2 + y) * w_ + (t.cx - kTile / 2)];
            const std::uint8_t* p = &ref.detail[std::size_t(y0 + y) * w_ + x0];
            const std::uint8_t* q = p + w_;
            for (int x = 0; x < kTile; ++x)
                total += std::uint32_t(std::abs(int(n[x]) * 256 - (a * p[x] + b * p[x + 1] + c * q[x] + d * q[x + 1])));
        }
        return float(total) / (256.0f * float(kTile * kTile));
    }

    std::array<Picture, 5> ring_{};
    std::size_t next_ = 0;
    int count_ = 0, w_ = 0, h_ = 0;
    std::int64_t lastNs_ = 0, barNs_ = 0;
    bool slowTurn_ = false;
    float turning_ = 0.0f;  // pixels a second the phone has just been turning the picture
    std::vector<std::uint8_t> small_, smooth_, coarse_;
    std::vector<std::uint32_t> integral_;
    std::vector<Tile> tiles_;
    std::vector<float> errors_, speeds_, xs_, ys_;
    std::array<float, 4> fit_{};
    float phoneMaxPx_ = -1.0f;
    MotionReading last_{};
};

// Speed -> how much faster than Balanced the shutter should be (0 to kMaxEv, whole stops). Up at once, back in one go.
class MotionShutter {
   public:
    static constexpr float kMaxEv = 2.0f;
    // Blur allowed: this share of the picture's width (4 pixels of 4096).
    static constexpr float kBlurWidths = 0.001f;
    static constexpr std::int64_t kHoldNs = 900'000'000;     // after the last movement (a swing's turning points)
    static constexpr std::int64_t kLowerNs = 3'000'000'000;  // a slower subject lowers it only after this
    // Many areas shifting a little, not quite enough to count: near and far things slide past each other because the
    // phone moves (user, Dec 25: the shutter jumped while framing). A subject moves in one place.
    static constexpr float kSlidingShare = 0.12f;
    static constexpr std::int64_t kFollowEndNs = 200'000'000;
    static constexpr std::int64_t kFramingNs = 400'000'000;    // framing keeps what was there, this long at most

    // The highest ISO it goes to, digital gain included (user, Dec 27, a near dark room in DCG: ISO 11000 went to 45000 and
    // back at every small movement): past it a faster shutter costs more than the blur. Darker scenes stay on Balanced.
    static constexpr double kIsoTop = 12'800.0;

    void reset() noexcept { *this = MotionShutter{}; }

    // baseShutterNs / baseIso: what Balanced would use now; isoTop: the highest ISO there is, digital gain included
    // (past it the photo would get darker than Balanced's). zoom: digital zoom (it enlarges blur).
    float update(const MotionReading& m, std::int64_t nowNs, double baseShutterNs, double baseIso, double isoTop, float zoom) noexcept {
        if (m.seq != 0 && m.seq != seq_) {
            seq_ = m.seq;
            // Two readings of the last four: one alone may be a flicker (slow things show in every other one).
            const bool sliding = float(m.under) > kSlidingShare * float(std::max(1, m.textured));
            const bool blind = !m.valid || sliding || (m.framing && !(m.speed > 0.0f));
            if (blind && (sliding || !followed_) && movedNs_ != 0 && lastNs_ != 0 && framedNs_ < kFramingNs) {
                // Framing hides the scene: what moved before may still move.
                const std::int64_t step = std::clamp<std::int64_t>(nowNs - lastNs_, 0, 200'000'000);
                movedNs_ += step;
                framedNs_ += step;
            } else if (!blind) {
                framedNs_ = 0;
            }
            lastNs_ = nowNs;
            if (!blind) {
                history_ = (history_ << 1 | (m.speed > 0.0f ? 1u : 0u)) & 15u;
                const bool moving = (history_ & 1u) && (history_ & 14u);
                if (moving) speed_ = std::max(m.speed, nowNs - movedNs_ < kHoldNs ? speed_ * 0.97f : 0.0f);
                if (moving) {
                    movedNs_ = nowNs;
                    followed_ = m.framing;
                } else if (followed_ && movedNs_ != 0) {
                    // It was followed, the phone has stopped and nothing moves: no need to wait.
                    movedNs_ = std::min(movedNs_, nowNs - kHoldNs + kFollowEndNs);
                    followed_ = false;
                }
            }
        }
        const bool recent = movedNs_ != 0 && nowNs - movedNs_ < kHoldNs;
        float want = 0.0f;
        if (recent && speed_ > 0.0f && baseShutterNs > 0.0)
            want = float(std::log2(double(speed_) * std::max(1.0f, zoom) * baseShutterNs * 1e-9 / double(kBlurWidths)));
        want = std::clamp(std::ceil(want - 0.25f), 0.0f, kMaxEv);  // whole stops: fewer changes to look at
        const auto roomTo = [&](double top) { return baseIso > 0.0 && top > baseIso ? float(std::log2(top / baseIso)) : 0.0f; };
        const float room = roomTo(std::min(isoTop, kIsoTop));
        // A raised shutter isn't dropped by light that wavers around that limit.
        const float keepRoom = roomTo(std::min(isoTop, kIsoTop * 1.25));
        const float capped = std::min(want, std::floor(room * 2.0f) * 0.5f);
        if (capped >= ev_ || keepRoom < ev_) {
            ev_ = std::min(std::max(capped, 0.0f), std::max(room, 0.0f));
            keptNs_ = nowNs;
        } else if (!recent || nowNs - keptNs_ >= kLowerNs) {
            ev_ = std::max(capped, 0.0f);  // back in one go
            keptNs_ = nowNs;
        }
        return ev_;
    }
    [[nodiscard]] float ev() const noexcept { return ev_; }
    [[nodiscard]] float speed() const noexcept { return speed_; }

   private:
    std::uint64_t seq_ = 0;
    unsigned history_ = 0;
    bool followed_ = false;
    float speed_ = 0.0f, ev_ = 0.0f;
    std::int64_t movedNs_ = 0, keptNs_ = 0, lastNs_ = 0, framedNs_ = 0;
};

}  // namespace rawrcam::session
