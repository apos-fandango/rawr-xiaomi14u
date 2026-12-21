#include "encoding/dng/DngGainMapOpcode.h"

#include <algorithm>
#include <cmath>
#include <string>
#include <cstring>
#include <vector>

#include "geometry/CfaPattern.h"

namespace rawrcam::encoding::dng {
namespace {

// --- GainMap opcode params (big-endian), ported from the retired native
// DNG writer (opcode serializer + Camera2 gain-map adapter). ---
void be32(std::vector<uint8_t>& out, uint32_t v) {
    out.push_back(static_cast<uint8_t>((v >> 24) & 0xffu));
    out.push_back(static_cast<uint8_t>((v >> 16) & 0xffu));
    out.push_back(static_cast<uint8_t>((v >> 8) & 0xffu));
    out.push_back(static_cast<uint8_t>(v & 0xffu));
}
void be64(std::vector<uint8_t>& out, uint64_t v) {
    for (int s = 56; s >= 0; s -= 8) out.push_back(static_cast<uint8_t>((v >> s) & 0xffu));
}
void beFloat(std::vector<uint8_t>& out, float v) {
    uint32_t u;
    std::memcpy(&u, &v, 4);
    be32(out, u);
}
void beDouble(std::vector<uint8_t>& out, double v) {
    uint64_t u;
    std::memcpy(&u, &v, 8);
    be64(out, u);
}

// GainMap params for one channel; returns false on invalid input.
bool appendGainMapChannel(std::vector<uint8_t>& params, const DngGainMapArea& area, int channel, uint32_t mapRows,
                          uint32_t mapCols, const std::vector<float>& interleaved) {
    const auto src = rawrcam::geometry::cfaColorIndices(area.storedPattern);
    // Phase of `channel` (0=R,1=Ge,2=Go,3=B) within ActiveArea origin.
    int want = -1;
    uint32_t pr = 0, pc = 0;
    for (uint32_t r = 0; r < 2; ++r)
        for (uint32_t c = 0; c < 2; ++c) {
            const uint8_t color = src[((r + (area.top & 1u)) & 1u) * 2u + ((c + (area.left & 1u)) & 1u)];
            if (channel == 0 && color == 0) {
                want = 0;
                pr = r;
                pc = c;
            }
            if (channel == 3 && color == 2) {
                want = 3;
                pr = r;
                pc = c;
            }
            if (channel == 1 && color == 1 && r == 0) {
                want = 1;
                pr = r;
                pc = c;
            }
            if (channel == 2 && color == 1 && r == 1) {
                want = 2;
                pr = r;
                pc = c;
            }
        }
    if (want != channel) return false;
    const double spacingH = area.mapSpanH / double(mapCols - 1u);
    const double spacingV = area.mapSpanV / double(mapRows - 1u);
    be32(params, pr);
    be32(params, pc);
    be32(params, area.height);
    be32(params, area.width);
    be32(params, 0);  // plane
    be32(params, 1);  // planes
    be32(params, 2);  // rowPitch
    be32(params, 2);  // colPitch
    be32(params, mapRows);
    be32(params, mapCols);
    beDouble(params, spacingV);
    beDouble(params, spacingH);
    beDouble(params, area.mapOriginV);
    beDouble(params, area.mapOriginH);
    be32(params, 1);  // mapPlanes
    for (uint32_t y = 0; y < mapRows; ++y)
        for (uint32_t x = 0; x < mapCols; ++x)
            beFloat(params, interleaved[(size_t(y) * mapCols + x) * 4u + size_t(channel)]);
    return true;
}

}  // namespace

bool appendLensShadingGainMaps(TinyDngWriteParams& p, const rawrcam::metadata::FrameMetadataSnapshot& metadata,
                               const DngGainMapArea& area, std::string* error) {
    const auto& ls = metadata.lensShadingMap;
    const uint32_t cols = metadata.lensShadingMapWidth;
    const uint32_t rows = metadata.lensShadingMapHeight;
    const uint64_t points = uint64_t(cols) * uint64_t(rows);
    bool valid = cols >= 2 && rows >= 2 && points <= 65536u && ls.size() == size_t(points) * 4u;
    if (valid)
        for (float v : ls)
            if (!std::isfinite(v) || v < 1.0f) {
                valid = false;
                break;
            }
    if (!valid) {
        if (error) *error = "lens shading: invalid gain map";
        return false;
    }
    for (int ch = 0; ch < 4; ++ch) {
        std::vector<uint8_t> params;
        if (!appendGainMapChannel(params, area, ch, rows, cols, ls)) {
            if (error) *error = "lens shading: CFA phase resolution failed";
            return false;
        }
        p.opcodeParams.push_back(std::move(params));
    }
    p.opcodes.reserve(4);
    for (int ch = 0; ch < 4; ++ch) {
        tinydng_opcode op{};
        op.list = 2;
        op.id = 9;
        op.version = 0x01030000u;
        op.flags = 1;  // optional, matches legacy writer policy
        op.params = p.opcodeParams[size_t(ch)].data();
        op.params_size = p.opcodeParams[size_t(ch)].size();
        p.opcodes.push_back(op);
    }
    p.raw.opcodes = p.opcodes.data();
    p.raw.opcode_count = p.opcodes.size();
    return true;
}

bool appendLensDistortionWarp(TinyDngWriteParams& p, const rawrcam::geometry::LensDistortionModel& model,
                              uint32_t width, uint32_t height, std::string* error) {
    return appendLensDistortionWarp(p, model, width, height, 0u, 0u, width, height, error);
}

bool appendLensDistortionWarp(TinyDngWriteParams& p, const rawrcam::geometry::LensDistortionModel& model,
                              uint32_t width, uint32_t height, uint32_t cropX, uint32_t cropY, uint32_t cropWidth,
                              uint32_t cropHeight, std::string* error) {
    auto fit = rawrcam::geometry::fitWarpRectilinear(model, width, height);
    if (!fit) {
        if (error) *error = "lens distortion: calibration does not fit " + std::to_string(width) + "x" +
                            std::to_string(height);
        return false;
    }
    if (cropWidth == 0 || cropHeight == 0 || uint64_t(cropX) + cropWidth > width || uint64_t(cropY) + cropHeight > height) {
        if (error) *error = "lens distortion: crop outside the area";
        return false;
    }
    if (cropX != 0 || cropY != 0 || cropWidth != width || cropHeight != height) {
        // DNG WarpRectilinear works in units of the distance from the centre to the farthest corner of the image it is
        // applied to. A crop has a nearer farthest corner: s = full / crop, so r_crop = s * r_full, and the radial
        // coefficient of r^2i becomes kr_i / s^2i, the tangential ones kt / s.
        const double cx = fit->center[0] * width, cy = fit->center[1] * height;
        const double fullNorm = std::hypot(std::max(cx, width - cx), std::max(cy, height - cy));
        const double ccx = cx - cropX, ccy = cy - cropY;
        const double cropNorm = std::hypot(std::max(ccx, cropWidth - ccx), std::max(ccy, cropHeight - ccy));
        if (!(cropNorm > 0.0)) {
            if (error) *error = "lens distortion: empty crop";
            return false;
        }
        const double s = fullNorm / cropNorm;
        double scale = 1.0;
        for (auto& k : fit->kr) {
            k /= scale;
            scale *= s * s;
        }
        for (auto& k : fit->kt) k /= s;
        fit->center = {ccx / cropWidth, ccy / cropHeight};
    }
    std::vector<uint8_t> params;
    be32(params, 1);  // planes: one set for all
    for (double k : fit->kr) beDouble(params, k);
    for (double k : fit->kt) beDouble(params, k);
    beDouble(params, fit->center[0]);
    beDouble(params, fit->center[1]);
    p.opcodeParams.push_back(std::move(params));
    tinydng_opcode op{};
    op.list = 3;
    op.id = 1;
    op.version = 0x01030000u;
    op.flags = 1;  // optional: readers without it still render, uncorrected
    op.params = p.opcodeParams.back().data();
    op.params_size = p.opcodeParams.back().size();
    p.opcodes.push_back(op);
    // Pushing may move earlier params/opcodes: rebind them all, index-aligned.
    for (size_t i = 0; i < p.opcodes.size(); ++i) {
        p.opcodes[i].params = p.opcodeParams[i].data();
        p.opcodes[i].params_size = p.opcodeParams[i].size();
    }
    p.raw.opcodes = p.opcodes.data();
    p.raw.opcode_count = p.opcodes.size();
    return true;
}

void appendFixBadPixels(TinyDngWriteParams& p, const std::vector<int32_t>& points, uint32_t storedPattern,
                        uint32_t width, uint32_t height) {
    std::vector<uint8_t> params;
    // BayerPhase: the colour of the top-left photosite (0 red, 1 green on a red row, 2 green on a blue row, 3 blue).
    const auto c = rawrcam::geometry::cfaColorIndices(storedPattern);
    const uint32_t phase = c[0] == 0 ? 0u : c[0] == 2 ? 3u : (c[1] == 0 ? 1u : 2u);
    uint32_t count = 0;
    for (std::size_t i = 0; i + 1 < points.size(); i += 2)
        if (points[i] >= 0 && points[i + 1] >= 0 && uint32_t(points[i]) < width && uint32_t(points[i + 1]) < height) ++count;
    if (count == 0) return;
    params.reserve(12 + std::size_t(count) * 8);
    be32(params, phase);
    be32(params, count);
    be32(params, 0);  // no rectangles
    for (std::size_t i = 0; i + 1 < points.size(); i += 2) {
        if (points[i] < 0 || points[i + 1] < 0 || uint32_t(points[i]) >= width || uint32_t(points[i + 1]) >= height) continue;
        be32(params, uint32_t(points[i + 1]));  // row
        be32(params, uint32_t(points[i]));      // column
    }
    p.opcodeParams.push_back(std::move(params));
    tinydng_opcode op{};
    op.list = 1;
    op.id = 5;
    op.version = 0x01030000u;
    op.flags = 1;  // optional: a reader without it still renders, with the defects
    p.opcodes.push_back(op);
    // Pushing may move earlier params/opcodes: rebind them all, index-aligned.
    for (size_t i = 0; i < p.opcodes.size(); ++i) {
        p.opcodes[i].params = p.opcodeParams[i].data();
        p.opcodes[i].params_size = p.opcodeParams[i].size();
    }
    p.raw.opcodes = p.opcodes.data();
    p.raw.opcode_count = p.opcodes.size();
}

}  // namespace rawrcam::encoding::dng
