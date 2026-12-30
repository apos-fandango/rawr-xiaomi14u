#include "convert/DngConverter.h"

#include "convert/BayerResample.h"
#include "convert/NaturalBin.h"
#include "metadata/ExifTime.h"
#include "metadata/GpsMetadata.h"
#include "renderer/SourceCaptureExif.h"
#include "rawr/astro_stack/AstroStack.h"
#include "rawr/astro_stack/Trails.h"

#include <algorithm>
#include <atomic>
#include <cstdio>
#include <cstring>
#include <exception>
#include <chrono>
#include <fstream>
#include <future>
#include <array>
#include <cmath>
#include <memory>
#include <thread>

namespace rawrcam::convert {
namespace {

constexpr uint32_t kRecompressTile = 1024;  // even, Bayer-safe
constexpr uint32_t kDownscaleTile = 256;    // output rows produced per pass through the stages

struct Cancelled {};

struct Source {
    tinydng_context* ctx = nullptr;
    tinydng_document* doc = nullptr;
    const tinydng_image_info* info = nullptr;
    size_t index = 0;
    metadata::SourceGps gps;
    metadata::ExifTime modificationTime;
    metadata::ExifTime originalTime;
    metadata::ExifTime digitizedTime;

    Source() = default;
    Source(const Source&) = delete;
    Source& operator=(const Source&) = delete;
    ~Source() {
        if (doc) tinydng_document_destroy(ctx, doc);
        if (ctx) tinydng_context_destroy(ctx);
    }

    bool open(const std::string& path, std::string* error) {
        tinydng_error err{};
        tinydng_config config{};
        config.memory_cap_bytes = size_t(512) << 20;
        config.max_images = 64;
        config.max_image_pixels = 400000000ull;
        ctx = tinydng_context_create(&config, &err);
        if (!ctx) return fail(error, err.message);
        tinydng_open_options options{};
        options.flags = TINYDNG_OPEN_PARSE_SUBIFDS;
        if (tinydng_open_file(ctx, path.c_str(), &options, &doc, &err) != TINYDNG_OK) return fail(error, err.message);
        // The largest CFA image is the RAW; previews and thumbnails are not.
        for (size_t i = 0; i < tinydng_image_count(doc); ++i) {
            const auto* image = tinydng_image_get(doc, i);
            if (!image->cfa.present) continue;
            if (!info || uint64_t(image->width) * image->height > uint64_t(info->width) * info->height) {
                info = image;
                index = i;
            }
        }
        if (!info) return fail(error, "No Bayer RAW image in this DNG");
        if (info->samples_per_pixel != 1 || (info->sample_format != 0 && info->sample_format != 1) ||
            info->cfa.pattern_dim[0] != 2 || info->cfa.pattern_dim[1] != 2 || info->bits_per_sample < 8 ||
            info->bits_per_sample > 16 || (info->compression != 1 && info->compression != 7))
            return fail(error, "Only 8-16 bit Bayer DNGs, uncompressed or lossless JPEG, can be converted");
        if (info->width < 16 || info->height < 16 || (info->width & 1u) || (info->height & 1u))
            return fail(error, "DNG dimensions must be even and at least 16");
        gps = metadata::readSourceGps(*info, tinydng_image_get(doc, 0));
        return true;
    }

    // Image EXIF, or the document's when the RAW lives in a SubIFD.
    tinydng_exif exif(const ConvertOptions& options) {
        tinydng_exif out = info->exif;
        const tinydng_exif* root = tinydng_document_exif(doc);
        if (root && !out.make && !out.model && !out.datetime_original) out = *root;
        const auto* rootImage = tinydng_image_get(doc, 0);
        renderer::preserveSourceLensExif(out, info->exif, root, rootImage ? &rootImage->raw : nullptr);
        if (!out.orientation && root && root->orientation >= 1 && root->orientation <= 8)
            out.orientation = root->orientation;
        if (!out.orientation) out.orientation = 1;
        if (gps.gps && gps.exifVersion) {
            out.has_exif_version = 1;
            std::memcpy(out.exif_version, gps.exifVersion->data(), 4);
        }
        modificationTime = metadata::exifTime(options.wallClockUnixMillis, options.utcOffsetMinutes);
        out.datetime = modificationTime.dateTime.empty() ? nullptr : modificationTime.dateTime.data();
        out.offset_time = modificationTime.offset.empty() ? nullptr : modificationTime.offset.data();
        out.subsec_time = modificationTime.subsec.empty() ? nullptr : modificationTime.subsec.data();
        originalTime = metadata::readExifTime(info->exif, root, &tinydng_exif::datetime_original,
                              &tinydng_exif::offset_time_original, &tinydng_exif::subsec_time_original);
        digitizedTime = metadata::readExifTime(info->exif, root, &tinydng_exif::datetime_digitized,
                               &tinydng_exif::offset_time_digitized, &tinydng_exif::subsec_time_digitized);
        out.datetime_original = originalTime.dateTime.empty() ? nullptr : originalTime.dateTime.data();
        out.offset_time_original = originalTime.offset.empty() ? nullptr : originalTime.offset.data();
        out.subsec_time_original = originalTime.subsec.empty() ? nullptr : originalTime.subsec.data();
        out.datetime_digitized = digitizedTime.dateTime.empty() ? nullptr : digitizedTime.dateTime.data();
        out.offset_time_digitized = digitizedTime.offset.empty() ? nullptr : digitizedTime.offset.data();
        out.subsec_time_digitized = digitizedTime.subsec.empty() ? nullptr : digitizedTime.subsec.data();
        if ((out.offset_time || out.offset_time_original || out.offset_time_digitized) &&
            (!out.has_exif_version || std::memcmp(out.exif_version, "0231", 4) < 0)) {
            out.has_exif_version = 1;
            std::memcpy(out.exif_version, "0231", 4);
        }
        return out;
    }

    void preserveLensInfo(tinydng_raw_info& raw) const {
        const auto* root = tinydng_image_get(doc, 0);
        if (!raw.has_lens_info && root && root->raw.has_lens_info) {
            std::copy_n(root->raw.lens_info, 4, raw.lens_info);
            raw.has_lens_info = 1;
        }
    }

    static bool fail(std::string* error, const char* message) {
        if (error) *error = message && *message ? message : "Cannot read DNG";
        return false;
    }
};

uint32_t readBe32(const uint8_t* p) {
    return (uint32_t(p[0]) << 24) | (uint32_t(p[1]) << 16) | (uint32_t(p[2]) << 8) | uint32_t(p[3]);
}

void writeBe32(uint8_t* p, uint32_t value) {
    p[0] = uint8_t(value >> 24);
    p[1] = uint8_t(value >> 16);
    p[2] = uint8_t(value >> 8);
    p[3] = uint8_t(value);
}

// Black levels expanded to a 2x2 pattern anchored at the ActiveArea origin
// (DNG's own anchoring), index 2*row+col.
bool blackByPhase(const tinydng_raw_info& raw, double out[4], std::string* error) {
    uint32_t rows = 1, cols = 1;
    if (raw.has_black_level_repeat) {
        rows = raw.black_level_repeat[0];
        cols = raw.black_level_repeat[1];
    } else if (raw.black_level_present && raw.black_level_exact[1] != raw.black_level_exact[0]) {
        rows = cols = 2;
    }
    if (rows < 1 || rows > 2 || cols < 1 || cols > 2) {
        if (error) *error = "BlackLevel must repeat over 1x1, 1x2, 2x1 or 2x2";
        return false;
    }
    for (uint32_t i = 0; i < 4; ++i)
        out[i] = raw.black_level_present ? raw.black_level_exact[(i / 2 % rows) * cols + i % 2 % cols] : 0.0;
    return true;
}

// Bayer colors (R=0, G=1, B=2) in buffer phase order.
bool bayerColors(const tinydng_cfa& cfa, uint8_t out[4]) {
    for (int i = 0; i < 4; ++i) {
        const uint8_t plane = cfa.pattern[i];
        const uint8_t color = cfa.plane_color_count >= 3 && plane < cfa.plane_color_count ? cfa.plane_color[plane] : plane;
        if (color > 2) return false;
        out[i] = color;
    }
    return true;
}

void ensureExactBlack(tinydng_raw_info& raw, const double phase[4]) {
    for (int i = 0; i < 4; ++i) {
        raw.black_level_exact[i] = phase[i];
        raw.black_level[i] = int32_t(phase[i]);
    }
    raw.black_level_present = 1;
    raw.has_black_level_exact = 1;
    raw.black_level_repeat[0] = raw.black_level_repeat[1] = 2;
    raw.has_black_level_repeat = 1;
}

struct Writer {
    tinydng_write_io sink{};
    tinydng_writer* writer = nullptr;
    bool open = false;

    ~Writer() {
        if (open) sink.close(&sink);
    }

    bool create(tinydng_context* ctx, const std::string& path, const tinydng_write_image& image,
                uint8_t predictor, uint32_t tile, std::string* error) {
        tinydng_error err{};
        if (tinydng_write_io_open_file(ctx, path.c_str(), &sink, &err) != TINYDNG_OK)
            return Source::fail(error, err.message);
        open = true;
        tinydng_write_options options{};
        options.as_dng = 1;
        options.compression = 7;
        options.ljpeg_predictor = predictor;
        tinydng_tiling tiling{};
        tiling.tile_width = tiling.tile_length = tile;
        if (tinydng_writer_create(ctx, sink, &image, &options, &tiling, &writer, &err) != TINYDNG_OK)
            return Source::fail(error, err.message);
        return true;
    }

    bool tile(uint32_t index, const uint16_t* data, std::string* error) {
        tinydng_error err{};
        if (tinydng_writer_write_tile(writer, index, data, &err) != TINYDNG_OK) return Source::fail(error, err.message);
        return true;
    }

    bool finish(std::string* error) {
        tinydng_error err{};
        const bool ok = tinydng_writer_finish(writer, &err) == TINYDNG_OK;
        writer = nullptr;
        if (!ok) return Source::fail(error, err.message);
        return true;
    }
};

// All LJPEG predictors are lossless; keep the one that compresses a central
// sample best. Falls back to 1.
uint8_t choosePredictor(tinydng_context* ctx, const uint16_t* sample, uint32_t width, uint32_t height) {
    uint8_t best = 1;
    size_t bestSize = 0;
    for (uint8_t predictor = 1; predictor <= 7; ++predictor) {
        tinydng_error err{};
        tinydng_write_io sink{};
        if (tinydng_write_io_open_memory(ctx, &sink, &err) != TINYDNG_OK) continue;
        tinydng_write_image image{};
        image.width = width;
        image.height = height;
        image.samples_per_pixel = 1;
        image.bits_per_sample = 16;
        image.sample_format = 1;
        tinydng_write_options options{};
        options.compression = 7;
        options.ljpeg_predictor = predictor;
        tinydng_tiling tiling{};
        tiling.tile_width = width;
        tiling.tile_length = height;
        tinydng_writer* writer = nullptr;
        size_t size = 0;
        if (tinydng_writer_create(ctx, sink, &image, &options, &tiling, &writer, &err) == TINYDNG_OK &&
            tinydng_writer_write_tile(writer, 0, sample, &err) == TINYDNG_OK &&
            tinydng_writer_finish(writer, &err) == TINYDNG_OK) {
            uint8_t* blob = nullptr;
            if (tinydng_write_io_memory_take(ctx, &sink, &blob, &size, &err) == TINYDNG_OK)
                tinydng_buffer_free(ctx, blob);
        }
        sink.close(&sink);
        if (size && (!bestSize || size < bestSize)) {
            bestSize = size;
            best = predictor;
        }
    }
    return best;
}

// Decodes [x, y, w, h] as 16-bit codes.
bool decode(const Source& source, uint32_t x, uint32_t y, uint32_t w, uint32_t h, std::vector<uint16_t>* out,
            std::string* error) {
    tinydng_error err{};
    tinydng_decode_options options{};
    options.num_threads = 1;
    tinydng_pixels pixels{};
    if (tinydng_decode_region(source.ctx, source.doc, source.index, x, y, w, h, &options, &pixels, &err) !=
        TINYDNG_OK)
        return Source::fail(error, err.message);
    bool ok = pixels.width == w && pixels.height == h && pixels.samples_per_pixel == 1;
    if (ok) {
        out->resize(size_t(w) * h);
        if (pixels.bits_per_sample == 16)
            std::memcpy(out->data(), pixels.data, out->size() * 2);
        else if (pixels.bits_per_sample == 8)
            for (size_t i = 0; i < out->size(); ++i) (*out)[i] = pixels.data[i];
        else
            ok = false;
    }
    tinydng_pixels_free(source.ctx, &pixels);
    if (!ok) return Source::fail(error, "Unexpected decoded DNG layout");
    return true;
}

ConvertResult finished(ConvertResult result, const std::string& destination) {
    if (!result.ok) std::remove(destination.c_str());
    return result;
}


// Moves a 2x2 pattern anchored at the ActiveArea origin (top, left) to the
// 2x2 buffer phase (index 2*(y&1)+(x&1)), or back with the same call.
template <class T>
void reanchor(const T in[4], T out[4], uint32_t top, uint32_t left) {
    for (uint32_t r = 0; r < 2; ++r)
        for (uint32_t c = 0; c < 2; ++c) out[r * 2 + c] = in[((r + top) & 1u) * 2 + ((c + left) & 1u)];
}

// Pull-based row producers: each stage returns full-width rows of its own
// output, asking its input for just the rows it needs.
class Stage {
   public:
    virtual ~Stage() = default;
    uint32_t width = 0, height = 0;
    virtual void rows(uint32_t y0, uint32_t y1, std::vector<uint16_t>* out) = 0;
};

struct StageError {
    std::string message;
};

class SourceStage final : public Stage {
   public:
    explicit SourceStage(const Source& source) : source_(source) {
        width = source.info->width;
        height = source.info->height;
    }
    void rows(uint32_t y0, uint32_t y1, std::vector<uint16_t>* out) override {
        std::string error;
        if (!decode(source_, 0, y0, width, y1 - y0, out, &error)) throw StageError{error};
    }

   private:
    const Source& source_;
};

template <class Check>
void parallelRows(uint32_t rows, uint32_t step, Check& check, const std::function<void(uint32_t, uint32_t)>& body) {
    const unsigned workers = std::clamp(std::thread::hardware_concurrency(), 1u, 6u);
    std::vector<std::exception_ptr> errors(workers);
    std::atomic<bool> failed{false};
    std::vector<std::thread> threads;
    for (unsigned t = 0; t < workers; ++t)
        threads.emplace_back([&, t] {
            try {
                for (uint32_t y = t * step; y < rows && !failed; y += workers * step) {
                    check();
                    body(t, y);
                }
            } catch (...) {
                failed = true;
                errors[t] = std::current_exception();
            }
        });
    for (auto& thread : threads) thread.join();
    for (auto& e : errors)
        if (e) std::rethrow_exception(e);
}

class BinStage final : public Stage {
   public:
    BinStage(std::unique_ptr<Stage> input, const BinCalibration& calibration, BinQuantize quantize,
             std::function<void()> check)
        : input_(std::move(input)), check_(std::move(check)) {
        std::string error;
        if (!probe_.configure(calibration, quantize, input_->width, input_->height, &error)) throw StageError{error};
        for (unsigned i = 0; i < 6; ++i) {
            bins_.push_back(std::make_unique<NaturalBin2x>());
            bins_.back()->configure(calibration, quantize, input_->width, input_->height, nullptr);
        }
        width = probe_.outputWidth();
        height = probe_.outputHeight();
    }
    void rows(uint32_t y0, uint32_t y1, std::vector<uint16_t>* out) override {
        uint32_t top, bottom;
        probe_.sourceRows(y0, y1 - y0, &top, &bottom);
        input_->rows(top, bottom, &in_);
        out->resize(size_t(width) * (y1 - y0));
        const uint32_t iw = input_->width;
        parallelRows(y1 - y0, NaturalBin2x::kBandRows, check_, [&](uint32_t t, uint32_t y) {
            const uint32_t n = std::min(NaturalBin2x::kBandRows, y1 - y0 - y);
            bins_[t]->band(y0 + y, n, [&](uint32_t x, uint32_t sy) { return in_[size_t(sy - top) * iw + x]; },
                           check_, out->data() + size_t(y) * width, width);
        });
    }

   private:
    std::unique_ptr<Stage> input_;
    std::function<void()> check_;
    NaturalBin2x probe_;
    std::vector<std::unique_ptr<NaturalBin2x>> bins_;
    std::vector<uint16_t> in_;
};

class ResampleStage final : public Stage {
   public:
    ResampleStage(std::unique_ptr<Stage> input, uint32_t outWidth, uint32_t outHeight, uint16_t maxCode,
                  std::function<void()> check)
        : input_(std::move(input)), check_(std::move(check)) {
        if (!resample_.configure(input_->width, input_->height, outWidth, outHeight, maxCode))
            throw StageError{"Cannot resample to the requested size"};
        width = outWidth;
        height = outHeight;
    }
    void rows(uint32_t y0, uint32_t y1, std::vector<uint16_t>* out) override {
        uint32_t top, bottom;
        resample_.sourceRows(y0, y1 - y0, &top, &bottom);
        input_->rows(top, bottom, &in_);
        out->resize(size_t(width) * (y1 - y0));
        const uint32_t iw = input_->width;
        parallelRows(y1 - y0, 8, check_, [&](uint32_t, uint32_t y) {
            const uint32_t n = std::min(8u, y1 - y0 - y);
            resample_.band(y0 + y, n, [&](uint32_t x, uint32_t sy) { return double(in_[size_t(sy - top) * iw + x]); },
                           out->data() + size_t(y) * width, width);
        });
    }

   private:
    std::unique_ptr<Stage> input_;
    std::function<void()> check_;
    BayerResample resample_;
    std::vector<uint16_t> in_;
};

}  // namespace

bool BinnedRaw::build(const tinydng_raw_info& source, const tinydng_cfa& cfa, uint32_t sourceWidth,
                      uint32_t sourceHeight, uint32_t outputWidth, uint32_t outputHeight, uint16_t gain,
                      std::string* error) {
    auto fail = [&](const char* message) {
        if (error) *error = message;
        return false;
    };
    if (source.linearization_table_count) return fail("DNGs with a LinearizationTable cannot be downscaled");
    if (!source.white_level_present) return fail("Downscaling needs a WhiteLevel");
    const bool half = outputWidth * 2 == sourceWidth && outputHeight * 2 == sourceHeight;
    const double fx = double(outputWidth) / sourceWidth, fy = double(outputHeight) / sourceHeight;
    raw_ = source;
    cfa_ = cfa;
    uint32_t active[4] = {0, 0, sourceHeight, sourceWidth};
    if (source.has_active_area) std::copy(source.active_area, source.active_area + 4, active);
    if (active[0] >= active[2] || active[1] >= active[3] || active[2] > sourceHeight || active[3] > sourceWidth)
        return fail("Invalid ActiveArea");
    if (half && ((active[0] | active[1] | active[2] | active[3]) & 1u))
        return fail("Binning needs an ActiveArea with even coordinates");
    // Pixel boundaries scale with the image; exact for 2x, nearest otherwise.
    uint32_t scaled[4];
    for (int i = 0; i < 4; ++i)
        scaled[i] = uint32_t(std::lround(active[i] * (i % 2 ? fx : fy)));
    scaled[2] = std::min(scaled[2], outputHeight);
    scaled[3] = std::min(scaled[3], outputWidth);
    if (scaled[0] >= scaled[2] || scaled[1] >= scaled[3]) return fail("ActiveArea vanishes when downscaled");
    if (raw_.has_active_area) std::copy(scaled, scaled + 4, raw_.active_area);
    if (raw_.has_crop) {
        raw_.crop_origin[0] *= fx;
        raw_.crop_origin[1] *= fy;
        raw_.crop_size[0] *= fx;
        raw_.crop_size[1] *= fy;
    }
    // CFA, black levels and GainMap phases are anchored to the ActiveArea
    // origin; the buffer phase is preserved, so a change in origin parity
    // moves the anchored 2x2 patterns.
    const uint32_t shiftY = (active[0] ^ scaled[0]) & 1u, shiftX = (active[1] ^ scaled[1]) & 1u;
    double black[4];
    if (!blackByPhase(source, black, error)) return false;
    double anchored[4];
    for (uint32_t r = 0; r < 2; ++r)
        for (uint32_t c = 0; c < 2; ++c) {
            anchored[r * 2 + c] = black[((r + shiftY) & 1u) * 2 + ((c + shiftX) & 1u)] * gain;
            cfa_.pattern[r * 2 + c] = cfa.pattern[((r + shiftY) & 1u) * 2 + ((c + shiftX) & 1u)];
        }
    ensureExactBlack(raw_, anchored);
    raw_.white_level[0] = source.white_level[0] * gain;
    // NoiseProfile describes the source pixels, not the edge-adaptive output;
    // readers estimate noise when it is absent.
    raw_.noise_profile_count = 0;

    // Opcodes: four-phase GainMaps cover the new active area; normalized
    // lens corrections stay valid; anything else is refused.
    const uint32_t activeH = active[2] - active[0], activeW = active[3] - active[1];
    const uint32_t newH = scaled[2] - scaled[0], newW = scaled[3] - scaled[1];
    opcodes_.clear();
    params_.clear();
    opcodes_.reserve(source.opcode_count);
    params_.reserve(source.opcode_count);
    bool gainPhase[4]{};
    uint32_t gainMaps = 0;
    for (size_t i = 0; i < source.opcode_count; ++i) {
        const tinydng_opcode& in = source.opcodes[i];
        if (in.params_size && !in.params) return fail("DNG opcode parameters are unavailable");
        params_.emplace_back(in.params, in.params + in.params_size);
        auto& p = params_.back();
        if (in.id == 9u) {
            if (p.size() < 76u) return fail("Truncated GainMap opcode");
            const uint32_t top = readBe32(&p[0]), left = readBe32(&p[4]);
            const uint32_t bottom = readBe32(&p[8]), right = readBe32(&p[12]);
            const uint32_t plane = readBe32(&p[16]), planes = readBe32(&p[20]);
            const uint32_t rowPitch = readBe32(&p[24]), colPitch = readBe32(&p[28]);
            if (in.list != 2u || top > 1 || left > 1 || bottom != activeH || right != activeW || plane != 0 ||
                planes != 1 || rowPitch != 2 || colPitch != 2)
                return fail("This DNG's lens shading map cannot be downscaled");
            const uint32_t phase = top * 2 + left;
            if (gainPhase[phase]) return fail("Duplicate GainMap phase");
            gainPhase[phase] = true;
            ++gainMaps;
            writeBe32(&p[0], top ^ shiftY);
            writeBe32(&p[4], left ^ shiftX);
            writeBe32(&p[8], newH);
            writeBe32(&p[12], newW);
        } else if (in.id != 1u && in.id != 2u && in.id != 3u) {
            return fail("This DNG has a correction that cannot be downscaled");
        }
        tinydng_opcode out = in;
        out.params = p.empty() ? nullptr : p.data();
        opcodes_.push_back(out);
    }
    if (gainMaps && gainMaps != 4) return fail("Incomplete four-phase GainMap set");
    raw_.opcodes = opcodes_.empty() ? nullptr : opcodes_.data();
    raw_.opcode_count = opcodes_.size();
    // The writer emits generic opcodes; typed views still describe the source.
    raw_.gainmaps = nullptr;
    raw_.gainmap_count = 0;
    raw_.warps = nullptr;
    raw_.warp_count = 0;
    raw_.vignettes = nullptr;
    raw_.vignette_count = 0;
    return true;
}

ConvertResult recompressDng(const std::string& sourcePath, const std::string& destination,
                            const ConvertProgress& progress, const ConvertCancelled& cancelled,
                            const ConvertOptions& options) {
    ConvertResult result;
    Source source;
    if (!source.open(sourcePath, &result.error)) return result;
    const uint32_t w = source.info->width, h = source.info->height;
    tinydng_raw_info raw = source.info->raw;
    source.preserveLensInfo(raw);
    double black[4];
    if (!blackByPhase(raw, black, &result.error)) return result;
    if (raw.black_level_present) ensureExactBlack(raw, black);
    tinydng_exif exif = source.exif(options);
    tinydng_write_image image{};
    image.width = w;
    image.height = h;
    image.samples_per_pixel = 1;
    image.bits_per_sample = 16;
    image.sample_format = 1;
    image.cfa = &source.info->cfa;
    image.raw = &raw;
    image.exif = &exif;
    image.gps = source.gps.gps ? &*source.gps.gps : nullptr;

    const uint32_t across = (w + kRecompressTile - 1) / kRecompressTile;
    const uint32_t down = (h + kRecompressTile - 1) / kRecompressTile;
    std::vector<uint16_t> tile;
    {
        const uint32_t sw = std::min(kRecompressTile, w) & ~1u, sh = std::min(kRecompressTile, h) & ~1u;
        if (!decode(source, ((w - sw) / 2) & ~1u, ((h - sh) / 2) & ~1u, sw, sh, &tile, &result.error))
            return result;
        const uint8_t predictor = choosePredictor(source.ctx, tile.data(), sw, sh);
        Writer writer;
        if (!writer.create(source.ctx, destination, image, predictor, kRecompressTile, &result.error))
            return finished(result, destination);
        for (uint32_t ty = 0; ty < down; ++ty) {
            if (cancelled && cancelled()) {
                result.cancelled = true;
                result.error = "Cancelled";
                return finished(result, destination);
            }
            for (uint32_t tx = 0; tx < across; ++tx) {
                const uint32_t x = tx * kRecompressTile, y = ty * kRecompressTile;
                const uint32_t tw = std::min(kRecompressTile, w - x), th = std::min(kRecompressTile, h - y);
                // Edge tiles are passed packed at their clipped size.
                if (!decode(source, x, y, tw, th, &tile, &result.error)) return finished(result, destination);
                if (!writer.tile(ty * across + tx, tile.data(), &result.error)) return finished(result, destination);
            }
            if (progress) progress(ty + 1, down);
        }
        if (!writer.finish(&result.error)) return finished(result, destination);
    }
    result.ok = true;
    result.width = w;
    result.height = h;
    return result;
}


namespace {

// Natural-bin calibration of an image described by raw/cfa (buffer phase).
bool calibrationOf(const tinydng_raw_info& raw, const tinydng_cfa& cfa, BinCalibration* out, std::string* error) {
    double anchoredBlack[4], black[4];
    uint8_t anchoredColors[4], colors[4];
    if (!blackByPhase(raw, anchoredBlack, error)) return false;
    if (!bayerColors(cfa, anchoredColors)) {
        if (error) *error = "Downscaling needs an RGB Bayer pattern";
        return false;
    }
    const uint32_t top = raw.has_active_area ? raw.active_area[0] : 0, left = raw.has_active_area ? raw.active_area[1] : 0;
    reanchor(anchoredBlack, black, top, left);
    reanchor(anchoredColors, colors, top, left);
    const int32_t white = raw.white_level_present ? raw.white_level[0] : 0;
    if (white <= 0 || white > 65535) {
        if (error) *error = "Invalid WhiteLevel";
        return false;
    }
    out->white = uint16_t(white);
    double neutral[3] = {1, 1, 1};
    if (raw.has_as_shot_neutral)
        for (int c = 0; c < 3; ++c) neutral[c] = raw.as_shot_neutral[c];
    for (int i = 0; i < 4; ++i) {
        out->black[i] = float(black[i]);
        out->cfa[i] = colors[i];
        out->wbGains[i] = neutral[colors[i]] > 0 ? float(neutral[1] / neutral[colors[i]]) : 0.f;
    }
    return true;
}

}  // namespace

ConvertResult downscaleDng(const std::string& sourcePath, const std::string& destination, DngDownscale scale,
                           const ConvertProgress& progress, const ConvertCancelled& cancelled,
                           const ConvertOptions& options) {
    ConvertResult result;
    Source source;
    if (!source.open(sourcePath, &result.error)) return result;
    const auto* info = source.info;
    std::atomic<bool> stop{false};
    std::function<void()> check = [&] {
        if (stop.load(std::memory_order_relaxed) || (cancelled && cancelled())) {
            stop = true;
            throw Cancelled{};
        }
    };

    // Stage chain and the matching metadata chain.
    std::unique_ptr<Stage> stage;
    std::vector<std::unique_ptr<BinnedRaw>> metadata;
    try {
        stage = std::make_unique<SourceStage>(source);
        const tinydng_raw_info* raw = &info->raw;
        const tinydng_cfa* cfa = &info->cfa;
        auto bin = [&] {
            BinCalibration calibration;
            if (!calibrationOf(*raw, *cfa, &calibration, &result.error)) throw StageError{result.error};
            const BinQuantize quantize = BinQuantize::forWhiteLevel(calibration.white);
            const uint32_t iw = stage->width, ih = stage->height;
            stage = std::make_unique<BinStage>(std::move(stage), calibration, quantize, check);
            metadata.push_back(std::make_unique<BinnedRaw>());
            if (!metadata.back()->build(*raw, *cfa, iw, ih, stage->width, stage->height, quantize.gain, &result.error))
                throw StageError{result.error};
            raw = &metadata.back()->raw();
            cfa = &metadata.back()->cfa();
        };
        bin();
        if (scale == DngDownscale::Sixteenth) bin();
        if (scale == DngDownscale::Eighth) {
            // Half the 2x-binned pixel count: sqrt(2) per side, even dimensions.
            const uint32_t iw = stage->width, ih = stage->height;
            const uint32_t ow = uint32_t(iw / std::sqrt(2.0)) & ~1u, oh = uint32_t(ih / std::sqrt(2.0)) & ~1u;
            const uint16_t maxCode = uint16_t(raw->white_level[0]);
            stage = std::make_unique<ResampleStage>(std::move(stage), ow, oh, maxCode, check);
            metadata.push_back(std::make_unique<BinnedRaw>());
            if (!metadata.back()->build(*raw, *cfa, iw, ih, ow, oh, 1, &result.error)) throw StageError{result.error};
            raw = &metadata.back()->raw();
            cfa = &metadata.back()->cfa();
        }
    } catch (const StageError& e) {
        result.error = e.message;
        return result;
    }

    const uint32_t ow = stage->width, oh = stage->height;
    tinydng_exif exif = source.exif(options);
    tinydng_raw_info outputRaw = metadata.back()->raw();
    source.preserveLensInfo(outputRaw);
    tinydng_write_image image{};
    image.width = ow;
    image.height = oh;
    image.samples_per_pixel = 1;
    image.bits_per_sample = 16;
    image.sample_format = 1;
    image.cfa = &metadata.back()->cfa();
    image.raw = &outputRaw;
    image.exif = &exif;
    image.gps = source.gps.gps ? &*source.gps.gps : nullptr;

    const uint32_t across = (ow + kDownscaleTile - 1) / kDownscaleTile;
    const uint32_t down = (oh + kDownscaleTile - 1) / kDownscaleTile;
    std::vector<uint16_t> out, tile(size_t(kDownscaleTile) * kDownscaleTile);
    Writer writer;
    try {
        for (uint32_t ty = 0; ty < down; ++ty) {
            const uint32_t oy = ty * kDownscaleTile, rows = std::min(kDownscaleTile, oh - oy);
            stage->rows(oy, oy + rows, &out);
            if (ty == 0) {
                // Pick the predictor on the first band's centre, then open the output.
                const uint32_t pw = std::min(kDownscaleTile, ow) & ~1u, ph = rows & ~1u, px = ((ow - pw) / 2) & ~1u;
                std::vector<uint16_t> sample(size_t(pw) * ph);
                for (uint32_t r = 0; r < ph; ++r)
                    std::memcpy(&sample[size_t(r) * pw], &out[size_t(r) * ow + px], size_t(pw) * 2);
                const uint8_t predictor = choosePredictor(source.ctx, sample.data(), pw, ph);
                if (!writer.create(source.ctx, destination, image, predictor, kDownscaleTile, &result.error))
                    return finished(result, destination);
            }
            for (uint32_t tx = 0; tx < across; ++tx) {
                const uint32_t x = tx * kDownscaleTile, tw = std::min(kDownscaleTile, ow - x);
                // Edge tiles are passed packed at their clipped size.
                for (uint32_t r = 0; r < rows; ++r)
                    std::memcpy(&tile[size_t(r) * tw], &out[size_t(r) * ow + x], size_t(tw) * 2);
                if (!writer.tile(ty * across + tx, tile.data(), &result.error)) return finished(result, destination);
            }
            if (progress) progress(ty + 1, down);
        }
    } catch (const Cancelled&) {
        result.cancelled = true;
        result.error = "Cancelled";
        return finished(result, destination);
    } catch (const StageError& e) {
        result.error = e.message;
        return finished(result, destination);
    } catch (const std::exception& e) {
        result.error = e.what();
        return finished(result, destination);
    }
    if (!writer.finish(&result.error)) return finished(result, destination);
    result.ok = true;
    result.width = ow;
    result.height = oh;
    return result;
}

}  // namespace rawrcam::convert

// ---- X14U exposure bracket RAW merge (Dec 13) ----------------------------------------------------------------------
// Each frame's codes become scene light relative to the reference frame ((code - black) / (white - black) / its
// exposure ratio) and are averaged with weights: the brighter a frame the cleaner its shadows (weight = its exposure
// ratio), fading out as a pixel nears clipping (85-95 % of white, judged on the largest tap used). The darkest frame
// keeps a tiny weight everywhere, so what clips in every frame comes out as its clipped value, not black. Frames are
// resampled onto the reference per CFA site (bicubic within the same colour's 2x2 lattice). Written as a 16-bit CFA
// DNG: a 256 black pedestal (noise stays symmetric), white 65535 = the darkest frame's white, BaselineExposure
// raised by the headroom so the file opens at the reference's brightness.
namespace rawrcam::convert {
namespace {

struct BracketInfo {
    double black[4] = {0, 0, 0, 0};  // buffer phase
    double white = 0;
    double exposure = 0;
};

bool bracketInfo(const Source& source, BracketInfo* out, std::string* error) {
    const tinydng_raw_info& raw = source.info->raw;
    if (raw.linearization_table && raw.linearization_table_count) return Source::fail(error, "DNGs with a linearization table aren't supported");
    double anchored[4];
    if (!blackByPhase(raw, anchored, error)) return false;
    const uint32_t top = raw.has_active_area ? raw.active_area[0] : 0, left = raw.has_active_area ? raw.active_area[1] : 0;
    reanchor(anchored, out->black, top, left);
    out->white = raw.white_level_present ? raw.white_level[0] : double((1u << source.info->bits_per_sample) - 1u);
    for (double b : out->black)
        if (out->white <= b + 16) return Source::fail(error, "Invalid WhiteLevel");
    const tinydng_exif* e = &source.info->exif;
    if (!e->has_exposure_time) e = tinydng_document_exif(source.doc);
    if (e && e->has_exposure_time && e->exposure_time[1] > 0 && e->exposure_time[0] > 0) {
        const double iso = e->has_iso && e->iso > 0 ? double(e->iso) : 100.0;
        out->exposure = double(e->exposure_time[0]) / double(e->exposure_time[1]) * iso / 100.0;
    }
    return true;
}

// Catmull-Rom weights for a fractional offset t in [0, 1).
inline void cubicWeights(double t, double w[4]) {
    const double t2 = t * t, t3 = t2 * t;
    w[0] = -0.5 * t3 + t2 - 0.5 * t;
    w[1] = 1.5 * t3 - 2.5 * t2 + 1.0;
    w[2] = -1.5 * t3 + 2.0 * t2 + 0.5 * t;
    w[3] = 0.5 * t3 - 0.5 * t2;
}

}  // namespace

bool readBracketGreen(const std::string& path, BracketGreen* out, std::string* error) {
    Source source;
    if (!source.open(path, error)) return false;
    BracketInfo info;
    if (!bracketInfo(source, &info, error)) return false;
    uint8_t anchoredColors[4], colors[4];
    if (!bayerColors(source.info->cfa, anchoredColors)) return Source::fail(error, "Needs an RGB Bayer pattern");
    const tinydng_raw_info& raw = source.info->raw;
    reanchor(anchoredColors, colors, raw.has_active_area ? raw.active_area[0] : 0, raw.has_active_area ? raw.active_area[1] : 0);
    const uint32_t w = source.info->width, h = source.info->height;
    std::vector<uint16_t> codes;
    if (!decode(source, 0, 0, w, h, &codes, error)) return false;
    out->width = w / 2;
    out->height = h / 2;
    out->exposure = info.exposure;
    out->green.assign(size_t(out->width) * out->height, 0.f);
    for (uint32_t y = 0; y < out->height; ++y) {
        for (uint32_t x = 0; x < out->width; ++x) {
            double sum = 0;
            int n = 0;
            for (int p = 0; p < 4; ++p) {
                if (colors[p] != 1) continue;
                const uint32_t sx = 2 * x + uint32_t(p & 1), sy = 2 * y + uint32_t(p >> 1);
                sum += (double(codes[size_t(sy) * w + sx]) - info.black[p]) / (info.white - info.black[p]);
                ++n;
            }
            out->green[size_t(y) * out->width + x] = float(n ? sum / n : 0.0);
        }
    }
    return true;
}

BracketMergeResult mergeBracketDng(const std::vector<std::string>& paths, const std::vector<double>& exposures,
                                   const std::vector<std::array<double, 9>>& refToFrame, size_t ref,
                                   const std::string& destination, const ConvertProgress& progress,
                                   const ConvertCancelled& cancelled, const ConvertOptions& options,
                                   const std::vector<std::vector<float>>* ghost, uint32_t ghostWidth,
                                   uint32_t ghostHeight) {
    BracketMergeResult result;
    const size_t count = paths.size();
    if (count < 2 || exposures.size() != count || refToFrame.size() != count || ref >= count) {
        result.error = "Needs at least 2 frames";
        return result;
    }
    double darkest = exposures[0];
    size_t darkestIndex = 0;
    for (size_t i = 0; i < count; ++i) {
        if (!(exposures[i] > 0)) {
            result.error = "A frame's exposure is unknown";
            return result;
        }
        if (exposures[i] < darkest) { darkest = exposures[i]; darkestIndex = i; }
    }
    const double headroom = std::max(1.0, exposures[ref] / darkest);
    Source refSource;
    if (!refSource.open(paths[ref], &result.error)) return result;
    const uint32_t w = refSource.info->width, h = refSource.info->height;
    std::vector<float> sum(size_t(w) * h, 0.f), weight(size_t(w) * h, 0.f);
    const unsigned workers = std::clamp(std::thread::hardware_concurrency(), 1u, 6u);
    for (size_t k = 0; k < count; ++k) {
        if (cancelled && cancelled()) {
            result.cancelled = true;
            result.error = "Stopped";
            return result;
        }
        Source source;
        if (!source.open(paths[k], &result.error)) return result;
        if (source.info->width != w || source.info->height != h) {
            result.error = "The frames' sizes differ";
            return result;
        }
        BracketInfo info;
        if (!bracketInfo(source, &info, &result.error)) return result;
        std::vector<uint16_t> codes;
        if (!decode(source, 0, 0, w, h, &codes, &result.error)) return result;
        const double ratio = exposures[k] / exposures[ref];  // > 1: brighter than the reference
        const double base = ratio;                             // shadows: the brighter, the cleaner
        const double floorWeight = k == darkestIndex ? 1e-4 : 0.0;
        const auto& m = refToFrame[k];
        const std::vector<float>* moved =
            ghost && k < ghost->size() && (*ghost)[k].size() == size_t(ghostWidth) * ghostHeight && ghostWidth && ghostHeight
                ? &(*ghost)[k] : nullptr;
        const bool identity = m[0] == 1 && m[1] == 0 && m[2] == 0 && m[3] == 0 && m[4] == 1 && m[5] == 0 &&
                              m[6] == 0 && m[7] == 0 && m[8] == 1;
        std::vector<std::thread> threads;
        for (unsigned t = 0; t < workers; ++t) {
            threads.emplace_back([&, t] {
                for (uint32_t y = t; y < h; y += workers) {
                    for (uint32_t x = 0; x < w; ++x) {
                        const int phase = int((y & 1u) * 2 + (x & 1u));
                        const double black = info.black[phase], range = info.white - black;
                        double value, peak;
                        if (identity) {
                            value = (double(codes[size_t(y) * w + x]) - black) / range;
                            peak = value;
                        } else {
                            const double d = m[6] * x + m[7] * y + m[8];
                            if (std::abs(d) < 1e-9) continue;
                            const double fx = (m[0] * x + m[1] * y + m[2]) / d, fy = (m[3] * x + m[4] * y + m[5]) / d;
                            // The same colour's lattice: sites at px + 2i, py + 2j.
                            const double lx = (fx - double(x & 1u)) / 2.0, ly = (fy - double(y & 1u)) / 2.0;
                            const double ix = std::floor(lx), iy = std::floor(ly);
                            double wx[4], wy[4];
                            cubicWeights(lx - ix, wx);
                            cubicWeights(ly - iy, wy);
                            const int64_t maxI = int64_t(w / 2) - 1, maxJ = int64_t(h / 2) - 1;
                            double acc = 0;
                            peak = 0;
                            for (int j = 0; j < 4; ++j) {
                                const int64_t sj = std::clamp(int64_t(iy) - 1 + j, int64_t(0), maxJ);
                                const size_t row = size_t(2 * sj + int64_t(y & 1u)) * w;
                                double line = 0;
                                for (int i = 0; i < 4; ++i) {
                                    const int64_t si = std::clamp(int64_t(ix) - 1 + i, int64_t(0), maxI);
                                    const double c = double(codes[row + size_t(2 * si + int64_t(x & 1u))]);
                                    line += wx[i] * c;
                                    if ((i == 1 || i == 2) && (j == 1 || j == 2)) peak = std::max(peak, c);
                                }
                                acc += wy[j] * line;
                            }
                            value = (acc - black) / range;
                            peak = (peak - black) / range;
                        }
                        double fade = peak <= 0.85 ? 1.0 : peak >= 0.95 ? 0.0 : (0.95 - peak) / 0.10;
                        double keep = 1.0;
                        if (moved) {
                            const uint32_t gx = std::min(x / 2, ghostWidth - 1), gy = std::min(y / 2, ghostHeight - 1);
                            keep = 1.0 - double((*moved)[size_t(gy) * ghostWidth + gx]);
                        }
                        const double wgt = base * fade * keep + floorWeight;
                        if (wgt <= 0) continue;
                        const size_t at = size_t(y) * w + x;
                        sum[at] += float(wgt * value / ratio);
                        weight[at] += float(wgt);
                    }
                }
            });
        }
        for (auto& thread : threads) thread.join();
        if (progress) progress(uint32_t(k + 1), uint32_t(count + 1));
    }
    // Light relative to the reference's white -> codes over a 256 pedestal, the darkest frame's white at 65535.
    constexpr double kPedestal = 256.0;
    const double scale = (65535.0 - kPedestal) / headroom;
    std::vector<uint16_t> outCodes(size_t(w) * h);
    size_t clipped = 0;
    for (size_t i = 0; i < outCodes.size(); ++i) {
        const double v = weight[i] > 0 ? double(sum[i]) / double(weight[i]) : 0.0;
        if (weight[i] < 1e-3f) ++clipped;
        outCodes[i] = uint16_t(std::clamp(std::lround(kPedestal + v * scale), 0L, 65535L));
    }
    sum.clear();
    sum.shrink_to_fit();
    weight.clear();
    weight.shrink_to_fit();
    // The reference's metadata, black and white for the new codes, the headroom in BaselineExposure.
    tinydng_raw_info raw = refSource.info->raw;
    refSource.preserveLensInfo(raw);
    double pedestal[4] = {kPedestal, kPedestal, kPedestal, kPedestal};
    ensureExactBlack(raw, pedestal);
    for (int i = 0; i < 4; ++i) raw.white_level[i] = 65535;
    raw.white_level_present = 1;
    raw.baseline_exposure = (raw.has_baseline_exposure ? raw.baseline_exposure : 0.0) + std::log2(headroom);
    raw.has_baseline_exposure = 1;
    // Noise is lower and no longer the single frame's model.
    raw.noise_profile_count = 0;
    tinydng_exif exif = refSource.exif(options);
    // Dec 14: the added headroom also in the description, which Rawr's DNG editor reads to open the merge at the
    // reference frame's brightness (it doesn't apply BaselineExposure to its own captures, whose recipe carries their
    // brightness); other editors read BaselineExposure.
    char description[96];
    std::snprintf(description, sizeof description, "Rawr HDR merge headroom=%+.3f EV", std::log2(headroom));
    exif.image_description = description;
    tinydng_write_image image{};
    image.width = w;
    image.height = h;
    image.samples_per_pixel = 1;
    image.bits_per_sample = 16;
    image.sample_format = 1;
    image.cfa = &refSource.info->cfa;
    image.raw = &raw;
    image.exif = &exif;
    image.gps = refSource.gps.gps ? &*refSource.gps.gps : nullptr;
    const uint32_t across = (w + kRecompressTile - 1) / kRecompressTile;
    const uint32_t down = (h + kRecompressTile - 1) / kRecompressTile;
    std::vector<uint16_t> tile;
    auto cut = [&](uint32_t x, uint32_t y, uint32_t tw, uint32_t th) {
        tile.resize(size_t(tw) * th);
        for (uint32_t r = 0; r < th; ++r)
            std::memcpy(tile.data() + size_t(r) * tw, outCodes.data() + size_t(y + r) * w + x, size_t(tw) * 2);
    };
    {
        const uint32_t sw = std::min(kRecompressTile, w) & ~1u, sh = std::min(kRecompressTile, h) & ~1u;
        cut(((w - sw) / 2) & ~1u, ((h - sh) / 2) & ~1u, sw, sh);
        const uint8_t predictor = choosePredictor(refSource.ctx, tile.data(), sw, sh);
        Writer writer;
        if (!writer.create(refSource.ctx, destination, image, predictor, kRecompressTile, &result.error)) {
            std::remove(destination.c_str());
            return result;
        }
        for (uint32_t ty = 0; ty < down; ++ty) {
            for (uint32_t tx = 0; tx < across; ++tx) {
                const uint32_t x = tx * kRecompressTile, y = ty * kRecompressTile;
                cut(x, y, std::min(kRecompressTile, w - x), std::min(kRecompressTile, h - y));
                if (!writer.tile(ty * across + tx, tile.data(), &result.error)) {
                    std::remove(destination.c_str());
                    return result;
                }
            }
        }
        if (!writer.finish(&result.error)) {
            std::remove(destination.c_str());
            return result;
        }
    }
    if (progress) progress(uint32_t(count + 1), uint32_t(count + 1));
    result.ok = true;
    result.headroomEv = std::log2(headroom);
    result.clippedPercent = 100.0 * double(clipped) / double(outCodes.size());
    return result;
}


namespace {

// The bracket merge's writer, for any full-size CFA codes with the given metadata.
bool writeCodesDng(Source& ref, tinydng_raw_info& raw, tinydng_exif& exif, const std::vector<uint16_t>& codes,
                   uint32_t w, uint32_t h, const std::string& destination, std::string* error) {
    tinydng_write_image image{};
    image.width = w;
    image.height = h;
    image.samples_per_pixel = 1;
    image.bits_per_sample = 16;
    image.sample_format = 1;
    image.cfa = &ref.info->cfa;
    image.raw = &raw;
    image.exif = &exif;
    image.gps = ref.gps.gps ? &*ref.gps.gps : nullptr;
    const uint32_t across = (w + kRecompressTile - 1) / kRecompressTile;
    const uint32_t down = (h + kRecompressTile - 1) / kRecompressTile;
    std::vector<uint16_t> tile;
    auto cut = [&](uint32_t x, uint32_t y, uint32_t tw, uint32_t th) {
        tile.resize(size_t(tw) * th);
        for (uint32_t r = 0; r < th; ++r)
            std::memcpy(tile.data() + size_t(r) * tw, codes.data() + size_t(y + r) * w + x, size_t(tw) * 2);
    };
    const uint32_t sw = std::min(kRecompressTile, w) & ~1u, sh = std::min(kRecompressTile, h) & ~1u;
    cut(((w - sw) / 2) & ~1u, ((h - sh) / 2) & ~1u, sw, sh);
    const uint8_t predictor = choosePredictor(ref.ctx, tile.data(), sw, sh);
    Writer writer;
    if (!writer.create(ref.ctx, destination, image, predictor, kRecompressTile, error)) {
        std::remove(destination.c_str());
        return false;
    }
    for (uint32_t ty = 0; ty < down; ++ty) {
        for (uint32_t tx = 0; tx < across; ++tx) {
            const uint32_t x = tx * kRecompressTile, y = ty * kRecompressTile;
            cut(x, y, std::min(kRecompressTile, w - x), std::min(kRecompressTile, h - y));
            if (!writer.tile(ty * across + tx, tile.data(), error)) {
                std::remove(destination.c_str());
                return false;
            }
        }
    }
    if (!writer.finish(error)) {
        std::remove(destination.c_str());
        return false;
    }
    return true;
}

}  // namespace

namespace {
// Dec 19: a colour temperature's white on the Planckian locus (Kang et al. 2002, 1667 … 25000 K), as CIE xy.
std::array<double, 2> planckianXy(double t) {
    t = std::clamp(t, 1667.0, 25000.0);
    const double t2 = t * t, t3 = t2 * t;
    const double x = t <= 4000.0 ? -0.2661239e9 / t3 - 0.2343589e6 / t2 + 0.8776956e3 / t + 0.179910
                                 : -3.0258469e9 / t3 + 2.1070379e6 / t2 + 0.2226347e3 / t + 0.240390;
    const double x2 = x * x, x3 = x2 * x;
    const double y = t <= 2222.0 ? -1.1063814 * x3 - 1.34811020 * x2 + 2.18555832 * x - 0.20219683
                     : t <= 4000.0 ? -0.9549476 * x3 - 1.37418593 * x2 + 2.09137015 * x - 0.16748867
                                   : 3.0817580 * x3 - 5.87338670 * x2 + 3.75112997 * x - 0.37001483;
    return {x, y};
}

// The EXIF LightSource of a DNG calibration illuminant as a colour temperature (0: unknown).
double illuminantKelvin(uint16_t code) {
    switch (code) {
        case 1: case 4: case 9: return 5500;
        case 2: case 14: return 4150;
        case 3: return 2850;
        case 10: case 19: return 6500;
        case 11: return 7500;
        case 12: return 6430;
        case 13: return 5000;
        case 15: return 3450;
        case 17: return 2856;
        case 18: return 4874;
        case 20: return 5503;
        case 21: return 6504;
        case 22: return 7504;
        case 23: return 5003;
        case 24: return 3200;
        default: return 0;
    }
}

// The camera neutral (AsShotNeutral, green 1) of a white at [kelvin], from the DNG's ColorMatrix1/2 interpolated
// in inverse temperature, CameraCalibration and AnalogBalance (DNG spec, "Mapping Camera Color Space to CIE XYZ").
bool neutralForKelvin(const tinydng_raw_info& raw, double kelvin, double out[3]) {
    if (!raw.color_matrix_present) return false;
    const double t1 = illuminantKelvin(raw.calibration_illuminant1), t2 = illuminantKelvin(raw.calibration_illuminant2);
    bool two = false;
    for (double v : raw.color_matrix2) two = two || v != 0.0;
    two = two && t1 > 0 && t2 > 0 && t1 != t2;
    double w = 1.0;  // weight of matrix 1
    if (two) w = std::clamp((1.0 / kelvin - 1.0 / t2) / (1.0 / t1 - 1.0 / t2), 0.0, 1.0);
    double m[9], cc[9];
    for (int i = 0; i < 9; ++i) {
        m[i] = w * raw.color_matrix1[i] + (two ? (1.0 - w) * raw.color_matrix2[i] : 0.0);
        cc[i] = raw.camera_calibration_present
                    ? w * raw.camera_calibration1[i] + (two ? (1.0 - w) * raw.camera_calibration2[i] : 0.0)
                    : (i % 4 == 0 ? 1.0 : 0.0);
    }
    const auto xy = planckianXy(kelvin);
    const double xyz[3] = {xy[0] / xy[1], 1.0, (1.0 - xy[0] - xy[1]) / xy[1]};
    double cam[3], cal[3];
    for (int r = 0; r < 3; ++r) cam[r] = m[r * 3] * xyz[0] + m[r * 3 + 1] * xyz[1] + m[r * 3 + 2] * xyz[2];
    for (int r = 0; r < 3; ++r) cal[r] = cc[r * 3] * cam[0] + cc[r * 3 + 1] * cam[1] + cc[r * 3 + 2] * cam[2];
    for (int r = 0; r < 3; ++r) if (raw.has_analog_balance) cal[r] *= raw.analog_balance[r];
    if (cal[0] <= 0 || cal[1] <= 0 || cal[2] <= 0) return false;
    for (int r = 0; r < 3; ++r) out[r] = cal[r] / cal[1];
    return true;
}
}  // namespace

NightStackResult stackNightDng(const std::vector<std::string>& paths, const std::string& destination,
                               const NightStackOptions& night, const ConvertProgress& progress,
                               const ConvertCancelled& cancelled, const ConvertOptions& options) {
    NightStackResult result;
    const size_t count = paths.size();
    if (count < 2) {
        result.error = "Needs at least 2 DNG frames";
        return result;
    }
    auto stop = [&]() {
        if (cancelled && cancelled()) {
            result.cancelled = true;
            result.error = "Stopped";
            return true;
        }
        return false;
    };
    Source ref;
    if (!ref.open(paths.front(), &result.error)) return result;
    BracketInfo refInfo;
    if (!bracketInfo(ref, &refInfo, &result.error)) return result;
    uint8_t anchoredColors[4], colors[4];
    if (!bayerColors(ref.info->cfa, anchoredColors)) {
        result.error = "Needs an RGB Bayer pattern";
        return result;
    }
    const tinydng_raw_info& refRaw = ref.info->raw;
    const uint32_t top = refRaw.has_active_area ? refRaw.active_area[0] : 0;
    const uint32_t left = refRaw.has_active_area ? refRaw.active_area[1] : 0;
    reanchor(anchoredColors, colors, top, left);
    const uint32_t w = ref.info->width, h = ref.info->height;
    const uint32_t steps = uint32_t(count) + 1;
    // Each frame's codes, checked against the first frame's size.
    auto read = [&](size_t k, std::vector<uint16_t>* codes) {
        Source source;
        if (!source.open(paths[k], &result.error)) return false;
        if (source.info->width != w || source.info->height != h) {
            result.error = "The frames' sizes differ";
            return false;
        }
        return decode(source, 0, 0, w, h, codes, &result.error);
    };
    std::vector<uint16_t> out;
    float outputScale = 1.0f;
    if (night.mode == 0) {
        rawr::astro_stack::TrailsConfig cfg;
        cfg.width = w;
        cfg.height = h;
        for (int i = 0; i < 4; ++i) {
            cfg.black[i] = float(refInfo.black[i]);
            cfg.colorAt[i] = colors[i];
            // Dec 18: the trail's brightness from every site, white balanced (as shot; colors[] is per buffer phase).
            const double nc = refRaw.has_as_shot_neutral ? refRaw.as_shot_neutral[colors[i]] : 1.0;
            const double ng = refRaw.has_as_shot_neutral ? refRaw.as_shot_neutral[1] : 1.0;
            cfg.wbGains[i] = nc > 0 && ng > 0 ? float(ng / nc) : 1.0f;
        }
        cfg.white = float(refInfo.white);
        rawr::astro_stack::TrailsStack stack(cfg, night.log);
        // Dec 18 (user: ~1 s a frame for 203 frames): the next DNG is read while this one is stacked.
        std::vector<uint16_t> cur, next;
        bool okCur = read(0, &cur);
        double readMs = 0, addMs = 0;
        const auto clock0 = std::chrono::steady_clock::now();
        for (size_t k = 0; k < count; ++k) {
            if (!okCur || stop()) return result;
            std::future<std::pair<bool, double>> ahead;
            if (k + 1 < count)
                ahead = std::async(std::launch::async, [&, k]() {
                    const auto t0 = std::chrono::steady_clock::now();
                    std::string error;
                    Source source;
                    bool ok = source.open(paths[k + 1], &error);
                    if (ok && (source.info->width != w || source.info->height != h)) {
                        error = "The frames' sizes differ";
                        ok = false;
                    }
                    if (ok) ok = decode(source, 0, 0, w, h, &next, &error);
                    if (!ok) result.error = error;  // read only after get()
                    return std::make_pair(ok, std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count());
                });
            addMs += stack.add(cur.data());
            bool okNext = true;
            if (ahead.valid()) {
                const auto r = ahead.get();
                okNext = r.first;
                readMs += r.second;
            }
            if (progress) progress(uint32_t(k + 1), steps);
            if ((k + 1) % 25 == 0 && night.log) {
                char line[200];
                std::snprintf(line, sizeof line, "NIGHT_STACK_TIMING frames=%zu readMs=%.0f addMs=%.0f wallMs=%.0f", k + 1,
                              readMs / double(k + 1), addMs / double(k + 1),
                              std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - clock0).count() /
                                  double(k + 1));
                night.log(line);
            }
            std::swap(cur, next);
            okCur = okNext;
        }
        auto rendered = stack.render();
        out = std::move(rendered.cfa);
        result.frames = rendered.frames;
        result.hotPixels = rendered.hotPixels;
        result.dropped = rendered.dropped;
        result.filled = rendered.filled;
        result.aligned = rendered.moved;
    } else {
        // AstroStack reads the frames in row windows several times: they wait decoded in the temp folder.
        std::vector<std::string> files;
        auto cleanup = [&]() { for (const auto& f : files) std::remove(f.c_str()); };
        std::vector<uint16_t> codes;
        for (size_t k = 0; k < count; ++k) {
            if (stop()) { cleanup(); return result; }
            if (!read(k, &codes)) { cleanup(); return result; }
            files.push_back(night.tempDir + "/night_stack_" + std::to_string(k) + ".raw");
            std::ofstream f(files.back(), std::ios::binary);
            f.write(reinterpret_cast<const char*>(codes.data()), std::streamsize(codes.size() * 2));
            if (!f) {
                result.error = "Not enough space for the frames";
                cleanup();
                return result;
            }
            // Dec 19 (user: the bar ran to 96% and sat for a minute): decoding is the first 30% …
            if (progress) progress(uint32_t((k + 1) * 300 / count), 1000);
        }
        // … the stack the rest, by the bytes it has read: each frame about 3.7 times over its three passes (hot pixels,
        // stars, the stack). Reported from this thread only (it holds the JNI env).
        const auto mainThread = std::this_thread::get_id();
        const double expectedBytes = 3.7 * double(count) * double(w) * double(h) * 2.0;
        uint64_t readBytes = 0;
        uint32_t lastUnits = 300;
        rawr::astro_stack::Config cfg;
        cfg.combine = night.mode == 1 ? 0 : 1;
        cfg.fineStars = cfg.combine == 0;  // as the phone's own Stars
        cfg.greenOnDiagonal = colors[0] == 1;
        cfg.width = w;
        cfg.height = h;
        for (int i = 0; i < 4; ++i) cfg.black[i] = float(refInfo.black[i]);
        cfg.white = float(refInfo.white);
        // Averaging gains precision: codes widened 4x while they fit 16 bits (as Night's ASTRO DNG).
        outputScale = float(std::max(1.0, std::floor(65535.0 / std::max(1.0, refInfo.white))));
        outputScale = std::min(outputScale, 4.0f);
        cfg.outputScale = outputScale;
        cfg.reference = uint32_t(count / 2);
        // The lens: focal from the 35 mm equivalent (36 mm across), else the X14U 1x's.
        const tinydng_exif* e = &ref.info->exif;
        if (!e->has_focal_length_35mm) e = tinydng_document_exif(ref.doc);
        if (e && e->has_focal_length_35mm && e->focal_length_35mm > 0)
            cfg.focalPx = float(double(e->focal_length_35mm) * w / 36.0);
        std::vector<std::ifstream> streams(count);
        for (size_t k = 0; k < count; ++k) streams[k].open(files[k], std::ios::binary);
        try {
            auto stacked = rawr::astro_stack::stack(cfg, uint32_t(count),
                [&](uint32_t index, uint32_t y0, uint32_t rows, uint16_t* dst) {
                    auto& f = streams[index];
                    f.clear();
                    f.seekg(std::streamoff(size_t(y0) * w * 2));
                    f.read(reinterpret_cast<char*>(dst), std::streamsize(size_t(rows) * w * 2));
                    if (progress && std::this_thread::get_id() == mainThread) {
                        readBytes += uint64_t(rows) * w * 2;
                        const uint32_t units =
                            300 + uint32_t(std::min(689.0, 690.0 * double(readBytes) / std::max(1.0, expectedBytes)));
                        if (units >= lastUnits + 5) {
                            lastUnits = units;
                            progress(units, 1000);
                        }
                    }
                });
            out = std::move(stacked.cfa);
            result.frames = uint32_t(count);
            result.aligned = stacked.alignedFrames;
            result.hotPixels = stacked.hotPixels;
        } catch (const std::exception& error) {
            result.error = error.what();
            streams.clear();
            cleanup();
            return result;
        }
        streams.clear();
        cleanup();
    }
    if (out.size() != size_t(w) * h) {
        result.error = "Stack failed";
        return result;
    }
    tinydng_raw_info raw = ref.info->raw;
    ref.preserveLensInfo(raw);
    double black[4];
    if (!blackByPhase(raw, black, &result.error)) return result;
    for (double& b : black) b *= outputScale;
    if (raw.black_level_present || outputScale != 1.0f) ensureExactBlack(raw, black);
    for (int i = 0; i < 4; ++i) raw.white_level[i] = int32_t(std::min(65535.0, refInfo.white * outputScale));
    raw.white_level_present = 1;
    // Averaged frames: no longer one frame's noise.
    if (night.mode != 0) raw.noise_profile_count = 0;
    double fromKelvin[3];
    if (night.kelvin > 0 && neutralForKelvin(raw, double(night.kelvin), fromKelvin)) {
        for (int i = 0; i < 3; ++i) raw.as_shot_neutral[i] = fromKelvin[i];
        raw.has_as_shot_neutral = 1;
        if (night.log) {
            char line[200];
            std::snprintf(line, sizeof line, "NIGHT_STACK_WB kelvin=%d neutral=%.4f,%.4f,%.4f illuminants=%u,%u", night.kelvin,
                          fromKelvin[0], fromKelvin[1], fromKelvin[2], unsigned(raw.calibration_illuminant1),
                          unsigned(raw.calibration_illuminant2));
            night.log(line);
        }
    } else if (night.neutralSet) {
        for (int i = 0; i < 3; ++i) raw.as_shot_neutral[i] = night.neutral[i];
        raw.has_as_shot_neutral = 1;
    }
    tinydng_exif exif = ref.exif(options);
    std::string description = night.description;
    exif.image_description = description.empty() ? nullptr : description.data();
    if (!writeCodesDng(ref, raw, exif, out, w, h, destination, &result.error)) return result;
    if (progress) progress(steps, steps);
    result.ok = true;
    return result;
}

}  // namespace rawrcam::convert
