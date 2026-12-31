#include "encoding/OutputAspect.h"
#include "encoding/dng/DngMetadataAdapter.h"
#include "develop/HotPixelMemory.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <sstream>
#include <vector>

#ifdef __ANDROID__
#include <sys/system_properties.h>
#endif

#include "encoding/LensMetadata.h"
#include "encoding/dng/DngExif.h"
#include "develop/HotPixelConceal.h"
#include "encoding/dng/DngGainMapOpcode.h"
#include "encoding/dng/DngNoiseMeasure.h"
#include "encoding/dng/DngProvenance.h"
#include "geometry/CfaPattern.h"

namespace rawrcam::encoding::dng {
namespace {

using rawrcam::metadata::rectHeight;
using rawrcam::metadata::rectWidth;
using rawrcam::metadata::SensorGeometry;
using rawrcam::metadata::validRect;

// EXIF LightSource codes accepted as DNG CalibrationIlluminant.
std::optional<uint16_t> illuminant(int32_t value) {
    if ((value >= 1 && value <= 4) || (value >= 9 && value <= 24)) return static_cast<uint16_t>(value);
    return std::nullopt;
}

struct GeometryMap {
    uint32_t sensorOriginX = 0;
    uint32_t sensorOriginY = 0;
    uint32_t activeTop = 0, activeLeft = 0, activeBottom = 0, activeRight = 0;
    const char* mode = nullptr;
};

struct RectU32 {
    uint32_t top = 0, left = 0, bottom = 0, right = 0;
};

std::optional<GeometryMap> mapGeometry(const rawrcam::imaging::RawSnapshot& stored, bool reconstructedGeometry,
                                       const std::optional<RefinedPlace>& place,
                                       std::string* error) {
    const SensorGeometry& g = stored.metadata.cameraContext->geometry;
    // X14U: a refined part of the frame is placed in the whole frame's grid.
    const struct {
        uint32_t width, height;
        const rawrcam::metadata::FrameMetadataSnapshot& metadata;
    } frame{place ? place->fullWidth : stored.width, place ? place->fullHeight : stored.height, stored.metadata};
    if (reconstructedGeometry) {
        return GeometryMap{0, 0, 0, 0, frame.height, frame.width, "multiframe_reconstruction"};
    }
    if (!validRect(g.preCorrectionActiveArray)) {
        if (error) *error = "missing pre-correction active array";
        return std::nullopt;
    }
    const auto makeIntersection = [&](uint32_t ox, uint32_t oy) -> std::optional<RectU32> {
        const int64_t left = std::max<int64_t>(g.preCorrectionActiveArray.left, ox);
        const int64_t top = std::max<int64_t>(g.preCorrectionActiveArray.top, oy);
        const int64_t right =
            std::min<int64_t>(g.preCorrectionActiveArray.right, static_cast<int64_t>(ox) + frame.width);
        const int64_t bottom =
            std::min<int64_t>(g.preCorrectionActiveArray.bottom, static_cast<int64_t>(oy) + frame.height);
        if (right <= left || bottom <= top) return std::nullopt;
        return RectU32{static_cast<uint32_t>(top - oy), static_cast<uint32_t>(left - ox),
                       static_cast<uint32_t>(bottom - oy), static_cast<uint32_t>(right - ox)};
    };

    if (g.pixelArrayWidth == frame.width && g.pixelArrayHeight == frame.height) {
        auto a = makeIntersection(0, 0);
        if (!a) {
            if (error) *error = "pre-correction active array does not intersect full stored RAW";
            return std::nullopt;
        }
        return GeometryMap{0, 0, a->top, a->left, a->bottom, a->right, "full_pixel_array"};
    }
    // Vendor full-size modes (vivo 50 MP) stream the whole sensor at an integer
    // multiple of the advertised (binned) pixel array: the active area scales.
    for (const uint32_t k : {2u, 4u}) {
        if (g.pixelArrayWidth * k != frame.width || g.pixelArrayHeight * k != frame.height) continue;
        const auto scaled = [k](int32_t v) { return static_cast<uint32_t>(std::max<int32_t>(v, 0)) * k; };
        const RectU32 a{scaled(g.preCorrectionActiveArray.top), scaled(g.preCorrectionActiveArray.left),
                        std::min(frame.height, scaled(g.preCorrectionActiveArray.bottom)),
                        std::min(frame.width, scaled(g.preCorrectionActiveArray.right))};
        if (a.right <= a.left || a.bottom <= a.top) break;
        return GeometryMap{0, 0, a.top, a.left, a.bottom, a.right, "scaled_full_pixel_array"};
    }
    if (rectWidth(g.preCorrectionActiveArray) == frame.width &&
        rectHeight(g.preCorrectionActiveArray) == frame.height) {
        return GeometryMap{static_cast<uint32_t>(g.preCorrectionActiveArray.left),
                           static_cast<uint32_t>(g.preCorrectionActiveArray.top),
                           0,
                           0,
                           frame.height,
                           frame.width,
                           "rebased_pre_correction_active"};
    }
    if (validRect(frame.metadata.rawCropRegion) && rectWidth(frame.metadata.rawCropRegion) == frame.width &&
        rectHeight(frame.metadata.rawCropRegion) == frame.height) {
        const uint32_t ox = static_cast<uint32_t>(frame.metadata.rawCropRegion.left);
        const uint32_t oy = static_cast<uint32_t>(frame.metadata.rawCropRegion.top);
        auto a = makeIntersection(ox, oy);
        if (!a) {
            if (error) *error = "RAW crop does not intersect pre-correction active array";
            return std::nullopt;
        }
        return GeometryMap{ox, oy, a->top, a->left, a->bottom, a->right, "scaler_raw_crop_region"};
    }
    if (error) {
        std::ostringstream s;
        s << "unresolved stored RAW geometry: raw=" << frame.width << "x" << frame.height
          << " pixelArray=" << g.pixelArrayWidth << "x" << g.pixelArrayHeight
          << " preCorrection=" << g.preCorrectionActiveArray.left << "," << g.preCorrectionActiveArray.top << ","
          << g.preCorrectionActiveArray.right << "," << g.preCorrectionActiveArray.bottom;
        *error = s.str();
    }
    return std::nullopt;
}

// The lens's camera profile in place of the camera's calibration: its own
// matrices (no CameraCalibration: the profile describes this camera) and
// tables, so DNG editors render with it. Tables point into the profile, which
// the params keep alive.
void embedCameraProfile(TinyDngWriteParams& p, const rawrcam::color::DcpProfilePtr& dcp) {
    tinydng_raw_info& raw = p.raw;
    const auto& d = *dcp;
    p.dcp = dcp;
    raw.color_matrix_present = 1;
    std::copy(d.colorMatrix1.begin(), d.colorMatrix1.end(), raw.color_matrix1);
    raw.calibration_illuminant1 = d.illuminant1;
    if (d.forwardMatrix1) {
        std::copy(d.forwardMatrix1->begin(), d.forwardMatrix1->end(), raw.forward_matrix1);
        raw.has_forward_matrix1 = 1;
    }
    if (d.colorMatrix2) {
        std::copy(d.colorMatrix2->begin(), d.colorMatrix2->end(), raw.color_matrix2);
        raw.has_color_matrix2 = 1;
        raw.calibration_illuminant2 = d.illuminant2;
        if (d.forwardMatrix2) {
            std::copy(d.forwardMatrix2->begin(), d.forwardMatrix2->end(), raw.forward_matrix2);
            raw.has_forward_matrix2 = 1;
        }
    }
    const auto dims = [](const rawrcam::color::DcpHueSatTable& t, uint32_t* out) {
        out[0] = t.hues;
        out[1] = t.sats;
        out[2] = t.vals;
    };
    if (!d.hueSatMap1.empty()) {
        dims(d.hueSatMap1, raw.profile_hue_sat_map_dims);
        raw.profile_hue_sat_map_data1 = d.hueSatMap1.data.data();
        if (!d.hueSatMap2.empty()) raw.profile_hue_sat_map_data2 = d.hueSatMap2.data.data();
        raw.profile_hue_sat_map_encoding = d.hueSatMap1.encoding;
        raw.has_profile_hue_sat_map_encoding = d.hueSatMap1.encoding != 0;
    }
    if (!d.lookTable.empty()) {
        dims(d.lookTable, raw.profile_look_table_dims);
        raw.profile_look_table_data = d.lookTable.data.data();
        raw.profile_look_table_encoding = d.lookTable.encoding;
        raw.has_profile_look_table_encoding = d.lookTable.encoding != 0;
    }
    if (!d.toneCurve.empty()) {
        raw.profile_tone_curve_points = d.toneCurve.data();
        raw.profile_tone_curve_point_count = d.toneCurve.size();
    }
    if (d.baselineExposureOffset) {
        raw.baseline_exposure_offset = *d.baselineExposureOffset;
        raw.has_baseline_exposure_offset = 1;
    }
    if (d.defaultBlackRender) {
        raw.default_black_render = uint16_t(*d.defaultBlackRender);
        raw.has_default_black_render = 1;
    }
    // Editors list the embedded profile by name; copying it out stays allowed
    // unless the profile says otherwise.
    p.profileName = d.name.empty() ? "rawr lens profile" : d.name;
    p.profileCopyright = d.copyright;
    raw.profile_embed_policy = int8_t(std::min<uint32_t>(d.embedPolicy.value_or(0), 3));
    raw.has_profile_embed_policy = 1;
}

}  // namespace

void TinyDngWriteParams::rebind() noexcept {
    raw.unique_camera_model = uniqueModel.empty() ? nullptr : uniqueModel.data();
    exif.make = make.empty() ? nullptr : make.data();
    exif.model = model.empty() ? nullptr : model.data();
    exif.software = software.empty() ? nullptr : software.data();
    exif.datetime = datetime.empty() ? nullptr : datetime.data();
    exif.image_description = description.empty() ? nullptr : description.data();
    exif.datetime_original = dateOriginal.empty() ? nullptr : dateOriginal.data();
    exif.datetime_digitized = dateDigitized.empty() ? nullptr : dateDigitized.data();
    exif.offset_time = offsetTime.empty() ? nullptr : offsetTime.data();
    exif.offset_time_original = offsetOrig.empty() ? nullptr : offsetOrig.data();
    exif.offset_time_digitized = offsetDig.empty() ? nullptr : offsetDig.data();
    exif.subsec_time = subsec.empty() ? nullptr : subsec.data();
    exif.subsec_time_original = subsecOrig.empty() ? nullptr : subsecOrig.data();
    exif.subsec_time_digitized = subsecDig.empty() ? nullptr : subsecDig.data();
    exif.lens_make = lensMake.empty() ? nullptr : lensMake.data();
    exif.lens_model = lensModel.empty() ? nullptr : lensModel.data();
    raw.profile_name = profileName.empty() ? nullptr : profileName.data();
    raw.profile_copyright = profileCopyright.empty() ? nullptr : profileCopyright.data();
    image.cfa = &cfa;
    image.raw = &raw;
    image.exif = &exif;
    image.gps = gps ? &*gps : nullptr;
    if (!opcodes.empty()) {
        for (size_t i = 0; i < opcodes.size() && i < opcodeParams.size(); ++i) {
            opcodes[i].params = opcodeParams[i].data();
            opcodes[i].params_size = opcodeParams[i].size();
        }
        raw.opcodes = opcodes.data();
    }
    if (!privateData.empty()) {
        raw.rawr_private_data = reinterpret_cast<char*>(privateData.data());
    }
    if (!xmpPacket.empty()) {
        raw.xmp_packet.present = 1;
        raw.xmp_packet.type = 1;  // TIFF BYTE
        raw.xmp_packet.count = xmpPacket.size();
        raw.xmp_packet.data = reinterpret_cast<uint8_t*>(xmpPacket.data());
        raw.xmp_packet.size = xmpPacket.size();
    }
    if (!packedPixels.empty()) {
        pixelData = packedPixels.data();
        image.data = packedPixels.data();
    }
}

std::optional<TinyDngWriteParams> makeTinyDngWriteParams(const rawrcam::imaging::RawSnapshot& frame,
                                                         const DngCaptureContext& captureContext, std::string* error) {
    if (!frame.metadata.cameraContext) {
        if (error) *error = "missing pinned camera context";
        return std::nullopt;
    }
    if (frame.raw16.empty() || frame.width == 0 || frame.height == 0) {
        if (error) *error = "empty captured RAW";
        return std::nullopt;
    }
    const auto gm = mapGeometry(frame, captureContext.reconstructedGeometry, captureContext.refinedPlace, error);
    if (!gm) return std::nullopt;
    const auto& ctx = *frame.metadata.cameraContext;
    const auto sensorCode = static_cast<uint32_t>(ctx.camera2Cfa);
    if (!rawrcam::geometry::cfaPatternFromU32(sensorCode)) {
        if (error) *error = "unsupported Camera2 CFA";
        return std::nullopt;
    }
    using rawrcam::geometry::shiftCfaPatternCode;
    const uint32_t storedPattern = shiftCfaPatternCode(sensorCode, gm->sensorOriginX, gm->sensorOriginY);
    const uint32_t activePattern = shiftCfaPatternCode(storedPattern, gm->activeLeft, gm->activeTop);

    const auto& color = ctx.color;
    const auto illum1 = illuminant(color.referenceIlluminant1);
    if (!illum1 || !color.colorTransform1.valid) {
        if (error) *error = "missing valid primary DNG color calibration";
        return std::nullopt;
    }

    TinyDngWriteParams p{};

    // X14U (Dec 21, user): a digital-zoom or aspect-ratio still stores only its frame. It kept every pixel with a
    // DefaultCrop, but Google Photos (Android's DNG decoding) shows any DNG whose DefaultCrop is smaller than the image
    // as a grey tile. The crop is even (CFA phase and black pattern unchanged) and relative to the active area.
    const uint32_t activeW = uint32_t(gm->activeRight - gm->activeLeft), activeH = uint32_t(gm->activeBottom - gm->activeTop);
    const auto frameCrop = rawrcam::encoding::stillCrop(activeW, activeH, captureContext.cropZoom, captureContext.cropAspect);
    const bool cropped = !frameCrop.full(activeW, activeH) && frameCrop.width >= 16u && frameCrop.height >= 16u;
    // The crop in stored-image pixels.
    const uint32_t cropLeft = uint32_t(gm->activeLeft) + frameCrop.x, cropTop = uint32_t(gm->activeTop) + frameCrop.y;
    // X14U: where the stored data begins in that frame (a refined zoom holds only the zoom's part).
    const auto& place = captureContext.refinedPlace;
    if (place && (!cropped || cropLeft < place->x || cropTop < place->y || cropLeft + frameCrop.width > place->x + frame.width ||
                  cropTop + frameCrop.height > place->y + frame.height)) {
        if (error) *error = "refined zoom does not cover its frame";
        return std::nullopt;
    }

    // --- CFA ---
    p.cfa.present = 1;
    p.cfa.pattern_dim[0] = 2;
    p.cfa.pattern_dim[1] = 2;
    const auto bytes = rawrcam::geometry::cfaColorIndices(activePattern);
    for (int i = 0; i < 4; ++i) p.cfa.pattern[i] = bytes[size_t(i)];
    p.cfa.pattern_size = 4;
    p.cfa.plane_color[0] = 0;
    p.cfa.plane_color[1] = 1;
    p.cfa.plane_color[2] = 2;
    p.cfa.plane_color_count = 3;
    p.cfa.layout = 1;

    // --- RAW core ---
    tinydng_raw_info& raw = p.raw;
    raw.has_dng_version = 1;
    raw.dng_version[0] = 1;
    raw.dng_version[1] = 7;
    raw.has_dng_backward_version = 1;
    raw.dng_backward_version[0] = 1;
    raw.dng_backward_version[1] = 1;
    p.uniqueModel =
        captureContext.deviceMake + " " + captureContext.deviceModel + " / " + ctx.lensId + " / camera " + ctx.cameraId;
    raw.has_black_level_exact = 1;
    const auto black = rawrcam::geometry::reorderRggbByCode(frame.metadata.blackLevelPhysicalRggb, activePattern);
    for (int i = 0; i < 4; ++i) raw.black_level_exact[i] = black[size_t(i)];
    raw.black_level_present = 1;
    raw.has_black_level_repeat = 1;
    raw.black_level_repeat[0] = 2;
    raw.black_level_repeat[1] = 2;
    raw.white_level_present = 1;
    raw.white_level[0] = std::max(1, int(std::round(frame.metadata.effectiveWhiteLevel)));
    raw.has_active_area = 1;
    raw.active_area[0] = cropped ? 0u : gm->activeTop;
    raw.active_area[1] = cropped ? 0u : gm->activeLeft;
    raw.active_area[2] = cropped ? frameCrop.height : gm->activeBottom;
    raw.active_area[3] = cropped ? frameCrop.width : gm->activeRight;
    raw.has_crop = 1;
    // The whole stored frame (a crop is cut out of the data below).
    raw.crop_origin[0] = 0.0;
    raw.crop_origin[1] = 0.0;
    raw.crop_size[0] = double(cropped ? frameCrop.width : activeW);
    raw.crop_size[1] = double(cropped ? frameCrop.height : activeH);
    raw.has_default_scale = 1;
    raw.default_scale[0] = 1.0;
    raw.default_scale[1] = 1.0;
    if (ctx.dcpProfile) {
        embedCameraProfile(p, ctx.dcpProfile);
    } else {
        raw.color_matrix_present = 1;
        for (int i = 0; i < 9; ++i) raw.color_matrix1[i] = color.colorTransform1.rowMajor[size_t(i)];
        if (color.calibrationTransform1.valid) {
            for (int i = 0; i < 9; ++i) raw.camera_calibration1[i] = color.calibrationTransform1.rowMajor[size_t(i)];
            raw.camera_calibration_present = 1;
        }
        if (color.forwardMatrix1.valid) {
            for (int i = 0; i < 9; ++i) raw.forward_matrix1[i] = color.forwardMatrix1.rowMajor[size_t(i)];
            raw.has_forward_matrix1 = 1;
        }
        const auto illum2 = illuminant(color.referenceIlluminant2);
        if (illum2 && color.colorTransform2.valid) {
            raw.calibration_illuminant2 = *illum2;
            for (int i = 0; i < 9; ++i) raw.color_matrix2[i] = color.colorTransform2.rowMajor[size_t(i)];
            raw.has_color_matrix2 = 1;
            if (color.calibrationTransform2.valid) {
                for (int i = 0; i < 9; ++i) raw.camera_calibration2[i] = color.calibrationTransform2.rowMajor[size_t(i)];
                raw.has_camera_calibration2 = 1;
            }
            if (color.forwardMatrix2.valid) {
                for (int i = 0; i < 9; ++i) raw.forward_matrix2[i] = color.forwardMatrix2.rowMajor[size_t(i)];
                raw.has_forward_matrix2 = 1;
            }
        }
        raw.calibration_illuminant1 = *illum1;
    }
    raw.has_analog_balance = 1;
    raw.analog_balance[0] = raw.analog_balance[1] = raw.analog_balance[2] = 1.0;

    // AsShotNeutral (metadata only): RAW bytes are never white-balanced.
    const bool manualWb = frame.metadata.awbMode == 0;
    bool manualNeutralWritten = false;
    if (manualWb) {
        const auto& g = frame.metadata.colorCorrectionGainsRggb;
        const float green = 0.5f * (g[1] + g[2]);
        if (g[0] > 1.0e-6f && green > 1.0e-6f && g[3] > 1.0e-6f && std::isfinite(g[0]) && std::isfinite(green) &&
            std::isfinite(g[3])) {
            const float invR = 1.0f / g[0];
            const float invG = 1.0f / green;
            const float invB = 1.0f / g[3];
            const float peak = std::max({invR, invG, invB});
            if (peak > 1.0e-6f && std::isfinite(peak)) {
                raw.as_shot_neutral[0] = double(invR / peak);
                raw.as_shot_neutral[1] = double(invG / peak);
                raw.as_shot_neutral[2] = double(invB / peak);
                raw.has_as_shot_neutral = 1;
                manualNeutralWritten = true;
            }
        }
    }
    if (!manualNeutralWritten && frame.metadata.hasNeutralColorPoint) {
        for (int i = 0; i < 3; ++i) raw.as_shot_neutral[i] = frame.metadata.neutralColorPoint[size_t(i)];
        raw.has_as_shot_neutral = 1;
    }
    if (captureContext.baselineExposureEV && std::isfinite(*captureContext.baselineExposureEV)) {
        raw.baseline_exposure = *captureContext.baselineExposureEV;
        raw.has_baseline_exposure = 1;
        // BlackLevel is exact; a converter's automatic black subtraction
        // would be amplified by the lift and crush the shadows.
        if (raw.baseline_exposure > 0.0) {
            raw.default_black_render = 1;  // None
            raw.has_default_black_render = 1;
        }
    }

    // Lens (IFD0 LensInfo; the EXIF LensSpecification lives in DngExif).
    if (const auto specification = lensSpecification(ctx.availableFocalLengthsMm, widestLensAperture(ctx.availableApertures))) {
        std::copy(specification->begin(), specification->end(), raw.lens_info);
        raw.has_lens_info = 1;
    }

    bool noiseMeasured = false;
    if (captureContext.measureNoiseProfile && gm->activeRight > gm->activeLeft &&
        gm->activeBottom > gm->activeTop && frame.packedRowStrideBytes >= frame.width * 2u &&
        frame.raw16.size() >= size_t(frame.packedRowStrideBytes) * frame.height) {
        CfaNoiseInput input;
        input.data = frame.raw16.data() + size_t(gm->activeTop) * frame.packedRowStrideBytes +
                     size_t(gm->activeLeft) * 2u;
        input.width = gm->activeRight - gm->activeLeft;
        input.height = gm->activeBottom - gm->activeTop;
        input.rowStrideBytes = frame.packedRowStrideBytes;
        input.colors = rawrcam::geometry::cfaColorIndices(activePattern);
        input.black = rawrcam::geometry::reorderRggbByCode(frame.metadata.blackLevelPhysicalRggb, activePattern);
        if (place) {  // all of what is stored
            const uint32_t pattern = rawrcam::geometry::shiftCfaPatternCode(storedPattern, place->x, place->y);
            input.data = frame.raw16.data();
            input.width = frame.width;
            input.height = frame.height;
            input.colors = rawrcam::geometry::cfaColorIndices(pattern);
            input.black = rawrcam::geometry::reorderRggbByCode(frame.metadata.blackLevelPhysicalRggb, pattern);
        }
        input.white = frame.metadata.effectiveWhiteLevel;
        if (const auto measured = measureCfaNoiseProfile(input)) {
            for (size_t i = 0; i < 6; ++i) raw.noise_profile[i] = (*measured)[i];
            raw.noise_profile_count = 6;
            noiseMeasured = true;
        }
    }
    if (!noiseMeasured && frame.metadata.sensorNoiseProfile.size() >= 8) {
        const auto& n = frame.metadata.sensorNoiseProfile;
        std::array<std::array<double, 2>, 4> physical{};
        const auto assign = [&](int p0, int p1, int p2, int p3) {
            physical[0] = {n[size_t(2 * p0)], n[size_t(2 * p0 + 1)]};
            physical[1] = {n[size_t(2 * p1)], n[size_t(2 * p1 + 1)]};
            physical[2] = {n[size_t(2 * p2)], n[size_t(2 * p2 + 1)]};
            physical[3] = {n[size_t(2 * p3)], n[size_t(2 * p3 + 1)]};
        };
        switch (ctx.camera2Cfa) {
            case 0:
                assign(0, 1, 2, 3);
                break;
            case 1:
                assign(1, 0, 3, 2);
                break;
            case 2:
                assign(2, 3, 0, 1);
                break;
            case 3:
                assign(3, 2, 1, 0);
                break;
            default:
                break;
        }
        if (captureContext.noiseVarianceScale) {
            for (auto& site : physical) {
                site[0] *= (*captureContext.noiseVarianceScale)[0];
                site[1] *= (*captureContext.noiseVarianceScale)[1];
            }
        }
        raw.noise_profile[0] = physical[0][0];
        raw.noise_profile[1] = physical[0][1];
        raw.noise_profile[2] = (physical[1][0] + physical[2][0]) * 0.5;
        raw.noise_profile[3] = (physical[1][1] + physical[2][1]) * 0.5;
        raw.noise_profile[4] = physical[3][0];
        raw.noise_profile[5] = physical[3][1];
        raw.noise_profile_count = 6;
    }

    // GainMap OpcodeList2 from the Camera2 lens-shading map, always written when
    // the frame has one, whatever the app's lens shading setting or the HAL's
    // shading-applied flag: the stored CFA never has shading baked in, so the
    // DNG always describes the correction. Both flags are recorded in provenance.
    if (!frame.metadata.lensShadingMap.empty()) {
        DngGainMapArea area{gm->activeTop, gm->activeLeft, gm->activeBottom - gm->activeTop,
                            gm->activeRight - gm->activeLeft, storedPattern};
        if (cropped) {
            // The stored image is the crop; the map still covers the whole active area around it.
            area = DngGainMapArea{0u, 0u, frameCrop.height, frameCrop.width,
                                  rawrcam::geometry::shiftCfaPatternCode(storedPattern, cropLeft, cropTop)};
            area.mapOriginV = -double(frameCrop.y) / double(frameCrop.height);
            area.mapOriginH = -double(frameCrop.x) / double(frameCrop.width);
            area.mapSpanV = double(activeH) / double(frameCrop.height);
            area.mapSpanH = double(activeW) / double(frameCrop.width);
        }
        if (!appendLensShadingGainMaps(p, frame.metadata, area, error)) return std::nullopt;
    }
    // Lens profile distortion as WarpRectilinear (OpcodeList3), under the
    // same rule: written exactly when the app's render undistorts. A frame the
    // calibration doesn't fit keeps its DNG, uncorrected (provenance says so).
    if (const auto& lens = frame.metadata.cameraContext->profileDistortion;
        lens && captureContext.appDistortionCorrection)
        (void)appendLensDistortionWarp(p, *lens, activeW, activeH, cropped ? frameCrop.x : 0u, cropped ? frameCrop.y : 0u,
                                       cropped ? frameCrop.width : activeW, cropped ? frameCrop.height : activeH, nullptr);

    // X14U (Nov 19): sensor defects as a FixBadPixelsList, so DNG readers hide them as Rawr's own JPEG does. The
    // camera's map when it has one; else (X14U: none on any camera) found in this frame by the JPEG's rule. The CFA
    // bytes stay as captured.
    // Off by default since Nov 26: Android's DNG decoding (Google Photos, Xiaomi Gallery) rejects a DNG that holds
    // it, though the list follows the spec (a 3x 50 MP single frame with 20 points: grey in both; the same file with
    // an empty OpcodeList1 opens). Merges never wrote it, which made it look random. debug.rawr.dng_badpixels 1
    // writes it again (Lightroom and Windows read it).
    bool writeBadPixels = false;
#ifdef __ANDROID__
    {
        char value[PROP_VALUE_MAX] = {};
        writeBadPixels = __system_property_get("debug.rawr.dng_badpixels", value) > 0 && value[0] == '1';
    }
#endif
    if (writeBadPixels && !cropped && frame.width * sizeof(uint16_t) == frame.packedRowStrideBytes) {
        std::vector<int32_t> found;
        if (frame.metadata.hotPixelMap.empty()) {
            float blackMean = 0.0f;
            for (const float b : frame.metadata.blackLevelPhysicalRggb) blackMean += b * 0.25f;
            found = rawrcam::develop::detectHotPixelsInPackedRaw16(frame.raw16, frame.width, frame.height, blackMean,
                                                                   frame.metadata.effectiveWhiteLevel);
        }
        appendFixBadPixels(p, frame.metadata.hotPixelMap.empty() ? found : frame.metadata.hotPixelMap, storedPattern,
                           frame.width, frame.height);
    }

    fillDngExif(p, frame, captureContext);
    p.gps = captureContext.gps;
    p.exif.has_exif_version = 1;
    // CameraElevationAngle (pitch) is an EXIF 3.0 tag, so a level promotes the version like GPS does.
    std::memcpy(p.exif.exif_version, (p.gps || captureContext.level) ? "0300" : "0231", 4);
    if (captureContext.level) {
        const auto angle = rawrcam::metadata::elevationAngleRational(captureContext.level->pitchDeg);
        p.exif.camera_elevation_angle[0] = angle[0];
        p.exif.camera_elevation_angle[1] = angle[1];
        p.exif.has_camera_elevation_angle = 1;
        p.xmpPacket = rawrcam::metadata::levelXmpPacket(*captureContext.level);
    }

    p.privateData = buildDngProvenance(frame, captureContext, gm->mode);
    raw.rawr_private_data = reinterpret_cast<char*>(p.privateData.data());
    raw.rawr_private_size = p.privateData.size();

    // --- Bind owned strings (rebind() also repairs pointers after moves) ---
    p.rebind();

    if (!bindDngPixelPayload(p, frame, captureContext.compression, error)) return std::nullopt;
    // Dec 11 (user): hot pixels learned for this lens and RAW size are fixed in the DNG's own RAW data (same-colour
    // neighbours, as the JPEG conceals them), so every reader shows them fixed. A FixBadPixels list would leave the
    // data as captured, but Google Photos and Xiaomi Gallery show such a DNG grey (Nov 26). Only learned sites: each
    // stood out alone in two photos or in a covered-lens teach. debug.rawr.dng_fix_hot 0 keeps the RAW as captured.
    {
        bool fixHot = true;
#ifdef __ANDROID__
        char value[PROP_VALUE_MAX] = {};
        if (__system_property_get("debug.rawr.dng_fix_hot", value) > 0 && value[0] == '0') fixHot = false;
#endif
        if (captureContext.refinedGrid) fixHot = false;  // the merge left them out; their places are the sensor's
        if (!rawrcam::develop::hotPixelRule().on) fixHot = false;  // Dec 27: Settings → RAW → Hot pixel cleanup off
        const auto& camera = *frame.metadata.cameraContext;
        const std::string mapKey = camera.lensId.empty() ? camera.cameraId : camera.lensId;
        const auto learned =
            fixHot ? rawrcam::develop::HotPixelMemory::known(mapKey, frame.width, frame.height) : std::vector<int32_t>{};
        // X14U (Dec 21): and the warm-pixel clusters learned from this lens's merges, filled from 4 pixels out as in the JPEG.
        const auto warm =
            fixHot ? rawrcam::develop::HotPixelMemory::knownWarm(mapKey, frame.width, frame.height) : std::vector<int32_t>{};
        if (!learned.empty() || !warm.empty()) {
            const std::size_t bytes = std::size_t(frame.width) * frame.height * 2u;
            if (p.packedPixels.empty()) p.packedPixels.assign(p.pixelData, p.pixelData + bytes);
            std::size_t fixed = rawrcam::develop::concealHotPixelsInPackedRaw16(p.packedPixels, frame.width,
                                                                               frame.height, learned);
            fixed += rawrcam::develop::concealClustersInPackedRaw16(p.packedPixels, frame.width, frame.height, warm);
            p.pixelData = p.packedPixels.data();
            p.pixelBytes = p.packedPixels.size();
            p.image.data = p.pixelData;
            p.dngHotPixelsFixed = fixed;
        }
    }
    if (cropped) {
        // Cut the frame out of the (hot-pixel fixed) RAW and lay the image, strips or tiles out for its size.
        rawrcam::imaging::RawSnapshot cut;
        cut.width = frameCrop.width;
        cut.height = frameCrop.height;
        cut.packedRowStrideBytes = frameCrop.width * 2u;
        cut.raw16.resize(std::size_t(frameCrop.width) * frameCrop.height * 2u);
        const std::size_t fullRow = std::size_t(frame.width) * 2u;
        for (uint32_t y = 0; y < frameCrop.height; ++y)
            std::memcpy(cut.raw16.data() + std::size_t(y) * cut.packedRowStrideBytes,
                        p.pixelData + (std::size_t(cropTop - (place ? place->y : 0u)) + y) * fullRow +
                            std::size_t(cropLeft - (place ? place->x : 0u)) * 2u,
                        cut.packedRowStrideBytes);
        if (!bindDngPixelPayload(p, cut, captureContext.compression, error)) return std::nullopt;
        p.packedPixels = std::move(cut.raw16);
        p.pixelData = p.packedPixels.data();
        p.pixelBytes = p.packedPixels.size();
        p.image.data = p.pixelData;
    }
    return p;
}

}  // namespace rawrcam::encoding::dng
