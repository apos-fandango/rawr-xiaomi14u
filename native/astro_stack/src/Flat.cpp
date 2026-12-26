#include "rawr/astro_stack/Flat.h"

#include <algorithm>
#include <cmath>
#include <cstdlib>

namespace rawr::astro_stack {
namespace {

// Measured Dec 26; how is in Flat.h. The surfaces' typical error against the measured grids: 0.7% (1x), 0.4% (3x).
const Flat kWide{"1x_f163",
                 {{{0, 0, 0, -1.722323, -0.026495, -0.983523, 0, 0, 0, 0,  //
                    0.696902, 0.019413, 0.970843, 0.016304, 0.428233, -0.130007},
                   {0, 0, 0, -1.568860, -0.022601, -0.941280, 0, 0, 0, 0,  //
                    0.512181, 0.013779, 0.833942, 0.019098, 0.306356, -0.100700},
                   {0, 0, 0, -1.601689, -0.022000, -0.964990, 0, 0, 0, 0,  //
                    0.537503, 0.013998, 0.860625, 0.015586, 0.323922, -0.103435}}}};
const Flat kTele{"3x_f180",
                 {{{0, 0, 0, -0.524845, -0.013776, -0.309812, 0, 0, 0, 0,  //
                    0.167368, -0.010916, 0.259645, 0.001039, 0.155429, -0.053862},
                   {0, 0, 0, -0.547359, -0.018730, -0.382442, 0, 0, 0, 0,  //
                    0.108011, -0.006708, 0.301266, 0.006145, 0.134660, -0.047925},
                   {0, 0, 0, -0.532953, -0.017435, -0.366900, 0, 0, 0, 0,  //
                    0.114490, -0.008013, 0.302996, 0.004156, 0.137491, -0.050959}}}};

// Colour at each 2x2 position for a CFA code (0 R, 1 G, 2 B).
constexpr int kColours[4][4] = {{0, 1, 1, 2}, {1, 0, 2, 1}, {1, 2, 0, 1}, {2, 1, 1, 0}};

bool near(float a, float b, float tolerance) { return std::fabs(a - b) <= tolerance; }

}  // namespace

double Flat::relative(int colour, double u, double v) const {
    const double u2 = u * u, v2 = v * v, r2 = u2 + v2;
    const double t[kTerms] = {1,       u,       v,           u2,      u * v,       v2,      u2 * u,      u2 * v,
                              u * v2,  v2 * v,  u2 * u2,     u2 * u * v, u2 * v2,  u * v2 * v, v2 * v2,  r2 * r2 * r2};
    const auto& c = coef[std::size_t(std::clamp(colour, 0, 2))];
    double s = 0;
    for (int k = 0; k < kTerms; ++k) s += c[std::size_t(k)] * t[k];
    return std::exp(s);
}

const Flat* builtinFlat(const std::string& lensId, float focalLengthMm, float fNumber) {
    // The lens's zoom by its name: the in-sensor 2x has the 1x's focal length but reads only the middle of it.
    const float zoom = std::strtof(lensId.c_str(), nullptr);
    if (near(zoom, 1.0f, 0.1f) && near(focalLengthMm, 8.72f, 0.1f) && near(fNumber, 1.63f, 0.02f)) return &kWide;
    if (zoom >= 2.5f && zoom <= 4.0f && near(focalLengthMm, 12.28f, 0.15f) && near(fNumber, 1.8f, 0.03f)) return &kTele;
    return nullptr;
}

void flatShadingMap(const Flat& f, std::uint32_t cfa, std::uint32_t cols, std::uint32_t rows,
                    std::vector<float>& camera2Gains, std::array<std::vector<float>, 4>& gainsByPhase) {
    cols = std::max(2u, cols);
    rows = std::max(2u, rows);
    camera2Gains.assign(std::size_t(cols) * rows * 4, 1.0f);
    for (auto& g : gainsByPhase) g.assign(std::size_t(cols) * rows, 1.0f);
    const auto& colours = kColours[cfa & 3];
    for (std::uint32_t j = 0; j < rows; ++j)
        for (std::uint32_t i = 0; i < cols; ++i) {
            const double u = double(i) / (cols - 1) * 2 - 1, v = double(j) / (rows - 1) * 2 - 1;
            const std::size_t at = std::size_t(j) * cols + i;
            for (int p = 0; p < 4; ++p) {
                const int colour = colours[p];
                const float g = float(std::clamp(1.0 / std::max(f.relative(colour, u, v), 1e-3), 1.0, 64.0));
                gainsByPhase[std::size_t(p)][at] = g;
                const int ch = colour == 0 ? 0 : colour == 2 ? 3 : (p < 2 ? 1 : 2);
                camera2Gains[at * 4 + std::size_t(ch)] = g;
            }
        }
}

}  // namespace rawr::astro_stack
