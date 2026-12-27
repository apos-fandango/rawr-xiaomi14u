#include "camera/SensitivityScale.h"

#include <cassert>
#include <cmath>

using rawrcam::camera::realizedRequestIso;
using rawrcam::camera::SensitivityScale;

int main() {
    // As asked; rounding between the two scales isn't another ISO.
    assert(realizedRequestIso(161, 161, 1.0) == 161);
    assert(realizedRequestIso(50, 51, 1.0) == 50);
    assert(realizedRequestIso(161, 0, 1.0) == 161);
    assert(realizedRequestIso(161, 223, 0.0) == 161);
    // Still on the last ISO after the streams restarted, higher or lower.
    assert(realizedRequestIso(161, 223, 1.0) == 223);
    assert(realizedRequestIso(286, 153, 1.0) == 153);
    // DCG reports a quarter of what was asked; past its end it delivers less.
    assert(realizedRequestIso(3200, 800, 0.25) == 3200);
    assert(realizedRequestIso(1000, 800, 1.0) == 800);

    // Three frames on the last ISO don't change the scale, also while the request moves a little.
    SensitivityScale scale;
    scale.observe(223, 223);
    for (int iso : {161, 163, 161}) scale.observe(iso, 223);
    assert(*scale.ratio() == 1.0);
    scale.observe(161, 161);
    assert(*scale.ratio() == 1.0);

    // A wrong scale gives way as soon as another holds across a change of ISO, or stays.
    SensitivityScale wrong;
    wrong.seed(1.0);
    wrong.observe(400, 100);
    assert(*wrong.ratio() == 1.0);
    wrong.observe(800, 200);
    assert(std::abs(*wrong.ratio() - 0.25) < 1e-9);
    SensitivityScale still;
    still.seed(1.0);
    for (int i = 0; i + 1 < SensitivityScale::kFrames; ++i) still.observe(400, 100);
    assert(*still.ratio() == 1.0);
    still.observe(400, 100);
    assert(std::abs(*still.ratio() - 0.25) < 1e-9);
    return 0;
}
