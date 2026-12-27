// X14U movement-aware shutter: made-up viewfinder pictures (hand shake, noise, lamp banding, light changes, pans) must
// read as still, and a moving thing at its speed.
#include "session/SceneMotion.h"

#undef NDEBUG
#include <algorithm>
#include <cassert>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <random>
#include <vector>

namespace {
using namespace rawrcam::session;
constexpr int W = 320, H = 240;
constexpr float kTurnPx = 200.0f;  // pixels per radian (about the 1x)

// Smooth random texture, 0..255, any position.
struct Texture {
    std::vector<float> cells;
    explicit Texture(unsigned seed) : cells(256 * 256) {
        std::mt19937 g(seed);
        std::uniform_real_distribution<float> u(0.0f, 1.0f);
        for (float& c : cells) c = u(g);
    }
    float octave(float x, float y, float size) const {
        x = x / size + 1000.0f;
        y = y / size + 1000.0f;
        const int a = int(x), b = int(y);
        const float u = x - float(a), v = y - float(b);
        const auto at = [&](int i, int j) { return cells[std::size_t((j & 255) * 256 + (i & 255))]; };
        return (at(a, b) * (1 - u) + at(a + 1, b) * u) * (1 - v) + (at(a, b + 1) * (1 - u) + at(a + 1, b + 1) * u) * v;
    }
    float at(float x, float y) const {
        return 40.0f + 150.0f * (0.5f * octave(x, y, 34.0f) + 0.3f * octave(x, y, 11.0f) + 0.2f * octave(x, y, 5.0f));
    }
};

struct Case {
    float shake = 0, roll = 0, pan = 0, noise = 1.5f;
    float speed = 0;  // of the subject, pixels per second
    int subjectW = 44, subjectH = 44;
    float light = 0, banding = 0;
    // Framing from 1.0 s to 1.8 s: this speed at its peak; near things shift a quarter more. carried: moved, not turned.
    float frame = 0;
    bool carried = false, follow = false;
    bool plain = false;  // a flat wall behind it
    bool gyro = true;
    float baseIso = 400.0f, isoTop = 6400.0f;
    float contrast = 1.0f;
    // While the shutter is up, the sensor gets this much less light (past the highest analog ISO, 8 frames later).
    float darkEv = 0.0f;
    bool told = true;  // the detector knows
};
struct Result {
    float ev = 0, peakEv = 0, speed = 0, movingShare = 0;
    float firstAt = 0, settledAt = 0, framingEv = 0;  // seconds; the EV as framing ends
    float upShare = 0;  // from half a second after the first raise
    int changes = 0;
};

Result run(const Case& c, unsigned seed) {
    const Texture back(seed), front(seed + 50);
    std::mt19937 g(seed);
    std::normal_distribution<float> n;
    SceneMotion motion;
    MotionShutter shutter;
    float sx = 0, sy = 0, r = 0, vx = 0, vy = 0, vr = 0;
    int moving = 0, readings = 0, held = 0, heldUp = 0, changes = 0;
    float before = 0;
    float speeds = 0;
    Result out;
    std::vector<std::uint8_t> luma(std::size_t(W) * H);
    unsigned raisedBits = 0;  // the last frames' shutter, newest first
    for (int f = 0; f < 90; ++f) {
        const float t = float(f) / 30.0f;
        vx = 0.84f * vx + n(g) * c.shake * 0.19f;
        vy = 0.84f * vy + n(g) * c.shake * 0.19f;
        vr = 0.84f * vr + n(g) * c.roll * 0.19f;
        sx = (sx + vx) * 0.97f;
        sy = (sy + vy) * 0.97f;
        r = (r + vr) * 0.97f;
        const auto path = [&](float at) {
            const float a = std::clamp((at - 1.0f) / 0.8f, 0.0f, 1.0f);
            return c.frame * 0.8f * (a * 0.5f - std::sin(6.2832f * a) / 12.566f);
        };
        const float framed = path(t);
        const float px = c.pan * t + framed, ox = 40.0f + std::fmod(c.speed * t, 220.0f), oy = 96.0f;
        const float gain = 1.0f + c.light * std::clamp((t - 1.2f) / 0.3f, 0.0f, 1.0f);
        const float dark = (raisedBits >> 7 & 1u) ? c.darkEv : 0.0f, level = std::exp2(-dark / 2.2f);
        for (int y = 0; y < H; ++y)
            for (int x = 0; x < W; ++x) {
                const float u = float(x) - W * 0.5f, v = float(y) - H * 0.5f;
                const float X = W * 0.5f + u - r * v + sx, Y = H * 0.5f + v + r * u + sy;
                float value = c.plain ? 90.0f : back.at(X + px, Y);
                if (c.frame > 0 && X > 200.0f && Y > 120.0f) value = 0.8f * front.at(X + 1.25f * px, Y) + 20.0f;
                if (c.follow && X > 90 && X < 150 && Y > 40 && Y < 100) value = 0.8f * front.at(X, Y) + 40.0f;
                if (c.speed > 0 && X > ox && X < ox + float(c.subjectW) && Y > oy && Y < oy + float(c.subjectH))
                    value = 0.8f * front.at(X - ox, Y - oy) + 40.0f;
                value = (60.0f + (value - 60.0f) * c.contrast) * level;
                value = value * gain + c.banding * std::sin(6.2832f * (float(y) / 110.0f + t * 3.7f)) + n(g) * c.noise;
                luma[std::size_t(y) * W + std::size_t(x)] = std::uint8_t(std::clamp(value + 0.5f, 0.0f, 255.0f));
            }
        const auto ns = std::int64_t(1e9) + std::int64_t(double(t) * 1e9);
        const PhoneTurn turn{c.gyro, double(sx + (c.carried ? 0.0f : px)) / double(kTurnPx), double(sy) / double(kTurnPx), kTurnPx};
        const bool made = motion.offer(luma.data(), W, H, W, ns, 1.0f, turn, c.told ? dark : 0.0f);
        out.ev = shutter.update(motion.last(), ns, 33.3e6, double(c.baseIso), double(c.isoTop), 1.0f);
        raisedBits = raisedBits << 1 | (out.ev > 0 ? 1u : 0u);
        if (out.firstAt > 0.0f && t > out.firstAt + 0.5f) {
            ++held;
            heldUp += out.ev > 0;
            changes += out.ev != before;
        }
        before = out.ev;
        out.peakEv = std::max(out.peakEv, out.ev);
        if (out.ev >= 1.0f && out.firstAt == 0.0f) out.firstAt = t;
        if (out.ev > 0) out.settledAt = t;
        if (t < 1.75f) out.framingEv = out.ev;
        if (!made || f < 6) continue;
        ++readings;
        if (motion.last().speed > 0) {
            ++moving;
            speeds += motion.last().speed * float(W);
        }
    }
    out.movingShare = readings ? float(moving) / float(readings) : 0.0f;
    out.upShare = held ? float(heldUp) / float(held) : 0.0f;
    out.changes = changes;
    out.speed = moving ? speeds / float(moving) : 0.0f;
    return out;
}
}  // namespace

int main() {
    // Nothing moves by itself: Balanced, whatever the hands and the light do.
    const Case still[] = {
        {},
        {.noise = 4.0f},
        {.shake = 0.5f, .roll = 0.001f},
        {.shake = 0.5f, .roll = 0.001f, .gyro = false},
        {.shake = 1.5f, .roll = 0.002f, .noise = 2.5f},
        {.shake = 0.5f, .roll = 0.001f, .light = 0.5f},
        {.shake = 0.5f, .roll = 0.001f, .banding = 12.0f},
        {.shake = 0.5f, .roll = 0.001f, .pan = 60.0f},
        {.shake = 0.5f, .plain = true},
        // Framing: turned (slow, quick, very quick) and carried, with near and far things sliding past each other.
        {.shake = 0.3f, .frame = 60.0f},
        {.shake = 0.3f, .frame = 150.0f},
        {.shake = 0.3f, .frame = 300.0f},
        {.shake = 0.3f, .frame = 100.0f, .carried = true},
        // Shaky hands (about 5 degrees a second on the 1x), which is not framing.
        {.shake = 2.2f, .roll = 0.002f},
    };
    for (std::size_t i = 0; i < std::size(still); ++i)
        for (unsigned seed = 1; seed <= 4; ++seed) {
            const Result r = run(still[i], seed);
            if (r.peakEv > 0) std::printf("still %zu seed %u: peak %.1f share %.2f\n", i, seed, double(r.peakEv), double(r.movingShare));
            assert(r.peakEv == 0.0f);
        }
    // A subject moves: its speed is about right, and the shutter follows it.
    for (unsigned seed = 1; seed <= 4; ++seed) {
        const Result slow = run({.shake = 0.4f, .roll = 0.0005f, .speed = 20.0f}, seed);
        const Result fast = run({.shake = 0.4f, .roll = 0.0005f, .speed = 60.0f}, seed);
        const Result alone = run({.shake = 0.3f, .speed = 45.0f, .plain = true}, seed);
        std::printf("seed %u: 20 px/s -> %.0f, ev %.1f; 60 -> %.0f, ev %.1f; plain wall 45 -> %.0f, ev %.1f\n", seed,
                    double(slow.speed), double(slow.ev), double(fast.speed), double(fast.ev), double(alone.speed), double(alone.ev));
        assert(slow.movingShare > 0.3f && slow.speed > 12.0f && slow.speed < 32.0f && slow.ev >= 1.0f);
        assert(fast.movingShare > 0.6f && fast.speed > 40.0f && fast.ev == 2.0f);
        assert(alone.movingShare > 0.6f && alone.ev >= 1.5f);
        // The highest ISO is the limit: one stop left, one stop used; none left, Balanced.
        assert(run({.speed = 60.0f, .baseIso = 3200.0f}, seed).ev == 1.0f);
        assert(run({.speed = 60.0f, .baseIso = 6400.0f}, seed).peakEv == 0.0f);
    }
    // Shaky hands must not hide a subject, nor delay it (Dec 25: they did, for seconds).
    for (unsigned seed = 1; seed <= 6; ++seed) {
        const Result r = run({.shake = 2.2f, .roll = 0.002f, .speed = 60.0f}, seed);
        std::printf("seed %u: shaky hands, 60 px/s: first at %.2f s, ev %.1f\n", seed, double(r.firstAt), double(r.ev));
        assert(r.firstAt > 0.0f && r.firstAt < 0.35f && r.ev >= 1.5f);
    }
    // A dim scene: past the highest analog ISO the raised shutter darkens the sensor's picture. The detector must not
    // lose the subject by that (user's log, Dec 25, 3x at ISO 1118: raised, lost, dropped, again).
    for (const bool told : {false, true}) {
        float up = 0;
        int flips = 0;
        for (unsigned seed = 1; seed <= 6; ++seed) {
            const Result r = run({.shake = 0.4f, .noise = 0.4f, .speed = 45.0f, .plain = true, .contrast = 0.35f, .darkEv = 2.0f, .told = told}, seed);
            up += r.upShare / 6.0f;
            flips += r.changes;
            assert(!told || (r.upShare == 1.0f && r.changes == 0));
        }
        std::printf("dim scene, exposure %s: up %.0f%% of the time, %d changes\n", told ? "known" : "not known", double(100 * up), flips);
        assert(told || flips > 0);  // the scene does show the fault
    }
    // A subject the phone follows counts, and it is over within a second of both stopping.
    for (unsigned seed = 1; seed <= 4; ++seed) {
        const Result r = run({.shake = 0.3f, .frame = 150.0f, .follow = true}, seed);
        std::printf("seed %u: followed subject ev %.1f, settled at %.2f s\n", seed, double(r.framingEv), double(r.settledAt));
        assert(r.framingEv >= 1.0f && r.settledAt < 2.6f);
    }
    // It ends: held for a moment, then back in one go.
    {
        MotionShutter s;
        MotionReading m;
        m.valid = true;
        std::int64_t now = 1'000'000'000;
        for (int i = 0; i < 6; ++i, now += 66'000'000) {
            m.seq++;
            m.speed = 0.3f;
            s.update(m, now, 33.3e6, 400, 6400, 1);
        }
        assert(s.ev() == 2.0f);
        float last = 2.0f;
        std::int64_t leftAt = 0, doneAt = 0;
        const std::int64_t ended = now;
        for (int i = 0; i < 60; ++i, now += 66'000'000) {
            m.seq++;
            m.speed = 0.0f;
            const float ev = s.update(m, now, 33.3e6, 400, 6400, 1);
            assert(ev == last || ev == 0.0f);
            if (ev < 2.0f && !leftAt) leftAt = now;
            if (ev == 0.0f && !doneAt) doneAt = now;
            last = ev;
        }
        assert(leftAt - ended > 700'000'000 && doneAt == leftAt && doneAt - ended < 1'100'000'000);
        // One odd reading changes nothing.
        m.seq++;
        m.speed = 0.5f;
        assert(s.update(m, now, 33.3e6, 400, 6400, 1) == 0.0f);
        // Framing (user's log, Dec 25): a few tiles over the bar, many just under it. It doesn't raise...
        m.framing = true;
        m.textured = 165;
        m.tiles = 8;
        m.speed = 0.25f;
        m.under = 60;
        for (int i = 0; i < 30; ++i, now += 33'000'000) {
            m.seq++;
            assert(s.update(m, now, 33.3e6, 400, 6400, 1) == 0.0f);
        }
        // ...nor drop what a subject had raised, for a moment.
        m.framing = false;
        m.under = 0;
        for (int i = 0; i < 6; ++i, now += 33'000'000) {
            m.seq++;
            s.update(m, now, 33.3e6, 400, 6400, 1);
        }
        assert(s.ev() == 2.0f);
        m.under = 60;
        for (int i = 0; i < 20; ++i, now += 33'000'000) {
            m.seq++;
            assert(s.update(m, now, 33.3e6, 400, 6400, 1) == 2.0f);
        }
        // A slightly slower subject doesn't make the shutter step back and forth.
        m.under = 0;
        for (int i = 0; i < 60; ++i, now += 33'000'000) {
            m.seq++;
            m.speed = i % 20 < 10 ? 0.07f : 0.3f;
            assert(s.update(m, now, 33.3e6, 400, 6400, 1) == 2.0f);
        }
        for (int i = 0; i < 60; ++i, now += 33'000'000) {
            m.seq++;
            m.speed = 0.0f;
            s.update(m, now, 33.3e6, 400, 6400, 1);
        }
        assert(s.ev() == 0.0f);
        // Bright light: the shutter is short enough already.
        for (int i = 0; i < 6; ++i, now += 66'000'000) {
            m.seq++;
            m.speed = 0.3f;
            assert(s.update(m, now, 1.0e6, 50, 6400, 1) == 0.0f);
        }
        // Near darkness (user, Dec 27, DCG at ISO 11400 with gain to 51200): it stays on Balanced; ISO 12800 at most.
        const auto at = [&](MotionShutter& shutter, double iso) {
            float ev = 0.0f;
            for (int i = 0; i < 6; ++i, now += 66'000'000) {
                m.seq++;
                m.speed = 0.3f;
                ev = shutter.update(m, now, 33.3e6, iso, 51200, 1);
            }
            return ev;
        };
        MotionShutter dark, dim, fair;
        assert(at(dark, 11400) == 0.0f);
        assert(at(fair, 3000) == 2.0f);
        assert(at(dim, 6300) == 1.0f);
        assert(at(dim, 6600) == 1.0f && at(dim, 6300) == 1.0f);  // the light wavers: kept
        assert(at(dim, 11400) < 0.5f);
        assert(at(dim, 14000) == 0.0f);
    }
    std::puts("scene_motion_test ok");
    return 0;
}
