#include "camera/FarFocusCheck.h"

#include <cassert>

using namespace rawrcam::camera;
using Action = FarFocusCheck::Action;

namespace {
struct Run {
    FarFocusCheck check;
    std::uint64_t t = 1000;
    Action feed(float d, double detail) { return check.onReading({++t, d, detail}); }
    // To the move, the lens at [af] with [detail].
    void toInfinity(float af, double detail) {
        check.start(af, 0.5f, t);
        assert(feed(af, detail) == Action::None);
        assert(feed(af, detail * 1.02) == Action::GoToInfinity);
    }
    Action arrive(double detail) {
        assert(feed(0.60f, 1.0) == Action::None);  // on its way
        assert(feed(0.52f, detail) == Action::None && feed(0.52f, detail) == Action::None);  // settling
        assert(feed(0.52f, detail) == Action::None);
        return feed(0.49f, detail);
    }
};
}  // namespace

int main() {
    // Far readings only, and not where infinity is already.
    assert(FarFocusCheck::applies(0.646f, 0.5f) && FarFocusCheck::applies(0.35f, 0.5f));
    assert(!FarFocusCheck::applies(0.52f, 0.5f) && !FarFocusCheck::applies(1.0f, 0.5f) && !FarFocusCheck::applies(0.7f, 0.0f));
    {
        Run r;  // the user's 2x: infinity much sharper
        r.toInfinity(0.646f, 100);
        assert(r.arrive(170) == Action::KeepInfinity && !r.check.running());
    }
    {
        Run r;  // a subject at 4 m: autofocus was right
        r.toInfinity(0.75f, 100);
        assert(r.arrive(60) == Action::KeepAutofocus);
    }
    {
        Run r;  // nothing to see in the box: autofocus stays
        r.toInfinity(0.62f, 100);
        assert(r.arrive(101) == Action::KeepAutofocus);
    }
    {
        Run r;  // movement
        r.check.start(0.62f, 0.5f, r.t);
        assert(r.feed(0.62f, 100) == Action::None && r.feed(0.62f, 140) == Action::GiveUp && !r.check.moved());
    }
    {
        Run r;  // a photo before anything was seen at infinity: back; after one frame there: by that frame
        r.toInfinity(0.62f, 100);
        assert(r.check.finish() == Action::KeepAutofocus);
        r.toInfinity(0.62f, 100);
        (void)r.feed(0.5f, 150), (void)r.feed(0.5f, 150), (void)r.feed(0.5f, 150);
        assert(r.check.finish() == Action::KeepInfinity);
        r.check.start(0.62f, 0.5f, r.t);
        assert(r.check.finish() == Action::GiveUp && r.check.finish() == Action::None);
    }
    {
        FarFocusCheck c;
        c.start(0.62f, 0.5f, 5'000'000'000ull);
        assert(!c.timedOut(5'500'000'000ull) && c.timedOut(6'000'000'000ull));
        assert(c.onReading({4'000'000'000ull, 0.62f, 100}) == Action::None);  // a frame from before
    }
    {
        const auto a = farFocusRect(1938, 1556, 2346, 1862, 4096, 3072);
        assert(a[2] == 408 && a[3] == 384 && a[0] == 1938 && a[1] % 2 == 0);
        const auto b = farFocusRect(3900, 0, 4096, 100, 4096, 3072);
        assert(b[0] + b[2] <= 4096 && b[1] == 0 && b[2] == 384);
        const auto c = farFocusRect(0, 0, 10, 10, 200, 100);
        assert(c[2] == 200 && c[3] == 100);
    }
    assert(farFocusInfinity(true, "0", "2") == 0.5f && farFocusInfinity(true, "2", "") == 0.5f);
    assert(farFocusInfinity(true, "0", "3") == 0.0f && farFocusInfinity(true, "4", "") == 0.0f &&
           farFocusInfinity(false, "0", "2") == 0.0f);
    FarFocusFeed feed;
    feed.noteStill();
    assert(!feed.stillStarting());
    feed.open({0, 0, 400, 400});
    feed.add({1, 0.5f, 2});
    feed.noteStill();
    assert(feed.wanted() && feed.stillStarting() && feed.take().size() == 1 && feed.take().empty());
    feed.open({0, 0, 400, 400});
    assert(!feed.stillStarting());
    feed.close();
    assert(!feed.wanted() && !feed.stillStarting());
    return 0;
}
