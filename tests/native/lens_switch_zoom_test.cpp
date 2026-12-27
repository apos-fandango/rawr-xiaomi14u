// X14U digital zoom across a lens switch: which camera's frames keep the crop they had.
#include "session/LensSwitchZoom.h"

#undef NDEBUG
#include <cassert>
#include <cstdio>

int main() {
    using rawrcam::session::LensSwitchZoom;
    {
        // App start: the saved lens is picked before any camera runs; the first camera zooms at once.
        LensSwitchZoom z;
        z.begin(0);
        assert(z.holdThrough(0) == 0);
        assert(z.holdThrough(1) == 0);
    }
    {
        // Camera 1 runs and a lens is picked: its last frames keep their crop, the next camera's take the new one.
        LensSwitchZoom z;
        assert(z.holdThrough(1) == 0);
        z.begin(1);
        assert(z.holdThrough(1) == 1);
        assert(z.holdThrough(2) == 0);
        assert(z.holdThrough(2) == 0);
    }
    {
        // Picking the lens in use changes nothing.
        LensSwitchZoom z;
        z.begin(3);
        z.cancel();
        assert(z.holdThrough(3) == 0);
    }
    std::puts("lens_switch_zoom_test ok");
}
