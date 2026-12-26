#pragma once
// The lens's light falloff for Night Astro. The camera's own shading map can't be relied on in the dark (it fades out,
// often to nothing) and at its strongest it still leaves the corners dark, which shows once Astro takes the sky down to
// near black. So the falloff is built in, measured once on a Xiaomi 14 Ultra (Dec 26):
//   1x, f/1.63: five photos of one wall, the phone turned so the same stones fall in the middle and in each corner.
//               Outer edge about 23% of the centre's light (the camera's map says 28%, paper on the lens 19%).
//   3x, f/1.8:  paper on the lens, checked against a scene shot on both lenses. Outer edge about 52%.
// It replaced the T-shirt / paper calibration of Dec 10, which reads wrong on so wide a lens as the 1x.
// Applied as the frame's lens-shading map (Camera2 layout), so the JPEG renderer and the DNG's GainMap both use it.
#include <array>
#include <cstdint>
#include <string>
#include <vector>

namespace rawr::astro_stack {

// Per colour (R, G, B), a smooth surface of log light over u, v in [-1, 1] (across and down the whole RAW frame);
// 0 at the brightest point.
struct Flat {
    // Log light: 1, u, v, u2, uv, v2, u3, u2v, uv2, v3, u4, u3v, u2v2, uv3, v4, (u2 + v2)^3.
    static constexpr int kTerms = 16;
    const char* name = "";
    std::array<std::array<double, kTerms>, 3> coef{};
    // Light relative to the brightest point (1 = the same).
    double relative(int colour, double u, double v) const;
};

// The built-in falloff for this lens and aperture, or nullptr (the camera's map is used). lensId is the lens's name
// ("1x", "3.2x"); the focal length (mm) tells this phone's 1x and 3x from other phones' lenses.
const Flat* builtinFlat(const std::string& lensId, float focalLengthMm, float fNumber);

// Camera2-layout lens-shading gains (cols x rows points over the frame's corners, 4 channels per point in
// [R, G_even, G_odd, B] order, gain = 1 / relative light >= 1). cfa: RGGB 0, GRBG 1, GBRG 2, BGGR 3. Also returns the
// gains per 2x2 position in the same grid (for the look).
void flatShadingMap(const Flat& f, std::uint32_t cfa, std::uint32_t cols, std::uint32_t rows,
                    std::vector<float>& camera2Gains, std::array<std::vector<float>, 4>& gainsByPhase);

}  // namespace rawr::astro_stack
