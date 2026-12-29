#pragma once

#include <atomic>

namespace rawrcam::camera {

// X14U Settings → Focus and exposure (Nov 17): whether continuous AF follows the main face, and whether exposure is
// set for it (Camera2 AE regions; rawr AE's matrix meter weights the face's AF area). Both on by default; a tapped
// focus or exposure point still takes priority.
struct FaceOptions {
    std::atomic<bool> focus{true};
    std::atomic<bool> exposure{true};
    // X14U (Nov 29): how long a tap's focus holds in continuous AF before AF goes back to faces / the whole frame
    // (Settings → Capture → Tap focus holds for); 0 = until the next tap (offered only with Focus on faces off).
    std::atomic<int> tapHoldMs{4000};
    // X14U (Dec 28, user: "in my olympus i have continue focus off"): Settings -> Capture -> Continuous AF. Off: in the
    // photo modes the lens stays where it last focused (CameraControlState::singleAf).
    std::atomic<bool> continuousAf{true};
    // X14U (Dec 29): Settings -> Capture -> Far check (FarFocusCheck.h).
    std::atomic<bool> farCheck{true};
};

inline FaceOptions& faceOptions() {
    static FaceOptions options;
    return options;
}

}  // namespace rawrcam::camera
