#include "capture/StillGpuWork.h"

#include <cassert>
#include <memory>

using rawrcam::capture::StillGpuWork;

namespace {
std::uint64_t open() {
    const auto counts = StillGpuWork::counts();
    return counts.opened - counts.done;
}
}  // namespace

int main() {
    // An empty ticket (a recovered photo) counts for nothing.
    { StillGpuWork::Ticket none; assert(!none.finish()); }
    assert(StillGpuWork::counts().opened == 0 && open() == 0);
    {
        auto first = StillGpuWork::Ticket::open();
        auto second = StillGpuWork::Ticket::open();
        assert(open() == 2);
        assert(first.finish());
        assert(!first.finish());  // once only
        assert(open() == 1);
        // A burst reloaded from its journal takes the ticket over.
        auto moved = std::make_unique<StillGpuWork::Ticket>(std::move(second));
        assert(!second.finish() && open() == 1);
        StillGpuWork::Ticket assigned;
        assigned = std::move(*moved);
        moved.reset();
        assert(open() == 1);
    }  // a photo that failed: its job goes, and the ticket with it
    assert(open() == 0 && StillGpuWork::counts().opened == 2);
    return 0;
}
