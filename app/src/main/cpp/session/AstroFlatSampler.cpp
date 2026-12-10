#include "session/AstroFlatSampler.h"

#include <sys/stat.h>
#include <sys/system_properties.h>

#include <cctype>
#include <chrono>
#include <cmath>
#include <cstdio>

#include "diagnostics/logging/NativeLog.h"
#include "geometry/CfaPattern.h"
#include "imaging/Raw16CpuSnapshot.h"

namespace rawrcam::session {
namespace {
std::uint64_t nowNs() {
    return std::uint64_t(
        std::chrono::duration_cast<std::chrono::nanoseconds>(std::chrono::steady_clock::now().time_since_epoch()).count());
}
std::string jsonEscape(const std::string& s) {
    std::string out;
    for (char c : s) {
        if (c == '"' || c == '\\') out += '\\';
        if (static_cast<unsigned char>(c) >= 0x20) out += c;
    }
    return out;
}
}  // namespace

void AstroFlatSampler::start() {
    std::lock_guard<std::mutex> lock(mutex_);
    last_ = {};
    error_.clear();
    saved_ = false;
    capturing_.store(false);
    lastLiveNs_.store(0);
    active_.store(true);
}

void AstroFlatSampler::stop() {
    active_.store(false);
    capturing_.store(false);
    std::lock_guard<std::mutex> lock(mutex_);
    std::vector<std::uint8_t>().swap(packed_);
    acc_.reset(0, 0);
}

void AstroFlatSampler::capture() {
    std::lock_guard<std::mutex> lock(mutex_);
    if (!active_.load()) return;
    error_.clear();
    saved_ = false;
    acc_.reset(0, 0);
    capturing_.store(true);
}

bool AstroFlatSampler::needsSample() const {
    if (!active_.load(std::memory_order_relaxed)) return false;
    if (capturing_.load(std::memory_order_relaxed)) return true;
    return nowNs() - lastLiveNs_.load(std::memory_order_relaxed) > 300'000'000ull;  // live checks about 3 times a second
}

bool AstroFlatSampler::sample(AImage* image, AHardwareBuffer* ahb, int acquireFenceFd, std::uint64_t,
                              const metadata::FrameMetadataSnapshot& metadata, int* gpuAcquireFenceFd) {
    if (gpuAcquireFenceFd) *gpuAcquireFenceFd = acquireFenceFd;
    if (!needsSample() || !image || !ahb || !gpuAcquireFenceFd) return false;
    std::lock_guard<std::mutex> lock(mutex_);
    lastLiveNs_.store(nowNs());
    const auto& camera = metadata.cameraContext;
    if (camera && camera->cfaBlock > 1) {
        error_ = "unsupported_lens";
        capturing_.store(false);
        return false;
    }
    int32_t w = 0, h = 0;
    if (AImage_getWidth(image, &w) != AMEDIA_OK || AImage_getHeight(image, &h) != AMEDIA_OK || w < 64 || h < 64)
        return false;
    packed_.resize(std::size_t(w) * std::size_t(h) * sizeof(std::uint16_t));
    const auto copied = rawrcam::imaging::copyRaw16AhbToPacked(image, ahb, acquireFenceFd, std::uint32_t(w),
                                                                std::uint32_t(h), packed_);
    *gpuAcquireFenceFd = copied.gpuAcquireFenceFd;
    if (!copied.success) {
        error_ = "read_failed: " + copied.error;
        capturing_.store(false);
        return false;
    }
    const auto blackByPhase = rawrcam::geometry::reorderRggbByCode(metadata.blackLevelPhysicalRggb, cfa_.load());
    float black[4];
    for (int i = 0; i < 4; ++i) black[i] = blackByPhase[std::size_t(i)];
    const float white = metadata.effectiveWhiteLevel;
    lens_ = camera ? camera->lensId : std::string();
    aperture_ = metadata.aperture.value_or(0.0f);
    const auto* raw = reinterpret_cast<const std::uint16_t*>(packed_.data());
    char prop[PROP_VALUE_MAX] = {};
    const bool strict = !(__system_property_get("debug.rawr.flat_check", prop) > 0 && prop[0] == '0');
    if (!capturing_.load()) {
        // Live: this frame alone.
        acc_.reset(std::uint32_t(w), std::uint32_t(h));
        acc_.add(raw, black, white);
        rawr::astro_stack::Flat f;
        last_ = rawr::astro_stack::fitFlat(acc_, black, f, strict);
        return true;
    }
    if (acc_.frames() == 0 || acc_.width() != std::uint32_t(w) || acc_.height() != std::uint32_t(h))
        acc_.reset(std::uint32_t(w), std::uint32_t(h));
    acc_.add(raw, black, white);
    if (acc_.frames() < kFrames) return true;
    capturing_.store(false);
    rawr::astro_stack::Flat flat;
    last_ = rawr::astro_stack::fitFlat(acc_, black, flat, strict);
    // Dec 10: the capture's result in the log (diagnostics zip), saved or not.
    auto logResult = [&](const char* outcome) {
        LOGI("ASTRO_FLAT_CAPTURE %s lens=%s aperture=%.2f frames=%u ok=%d reason=%s level=%.3f clipped=%.5f "
             "roughness=%.4f tilt=%.3f corner=%.3f offCentre=%.3f strict=%d path=%s error=%s",
             outcome, lens_.c_str(), double(aperture_), acc_.frames(), last_.ok ? 1 : 0, last_.reason.c_str(),
             last_.level, last_.clipped, last_.roughness, last_.tilt, last_.corner, last_.offCentre, strict ? 1 : 0,
             path_.c_str(), error_.c_str());
    };
    if (!last_.ok) {
        error_ = last_.reason;
        logResult("rejected");
        return true;
    }
    if (aperture_ <= 0.0f) {
        error_ = "no_aperture";
        logResult("rejected");
        return true;
    }
    ::mkdir((filesDir_ + "/astro_flats").c_str(), 0700);
    path_ = astroFlatPath(filesDir_, lens_, aperture_);
    const auto bytes = rawr::astro_stack::serializeFlat(flat);
    const std::string tmp = path_ + ".tmp";
    FILE* out = std::fopen(tmp.c_str(), "wb");
    const bool written = out && std::fwrite(bytes.data(), 1, bytes.size(), out) == bytes.size();
    if (out) std::fclose(out);
    if (!written || std::rename(tmp.c_str(), path_.c_str()) != 0) {
        std::remove(tmp.c_str());
        error_ = "write_failed";
        logResult("failed");
        return true;
    }
    saved_ = true;
    logResult("saved");
    return true;
}

std::string AstroFlatSampler::status() const {
    std::lock_guard<std::mutex> lock(mutex_);
    char buf[768];
    std::snprintf(buf, sizeof buf,
                  "{\"active\":%s,\"capturing\":%s,\"frames\":%u,\"target\":%u,\"ok\":%s,\"reason\":\"%s\","
                  "\"level\":%.3f,\"clipped\":%.5f,\"roughness\":%.4f,\"tilt\":%.3f,\"corner\":%.3f,\"lens\":\"%s\","
                  "\"aperture\":%.2f,\"saved\":%s,\"path\":\"%s\",\"error\":\"%s\"}",
                  active_.load() ? "true" : "false", capturing_.load() ? "true" : "false",
                  capturing_.load() ? acc_.frames() : 0u, kFrames, last_.ok ? "true" : "false",
                  jsonEscape(last_.reason).c_str(), last_.level, last_.clipped, last_.roughness, last_.tilt,
                  last_.corner, jsonEscape(lens_).c_str(), double(aperture_), saved_ ? "true" : "false",
                  jsonEscape(path_).c_str(), jsonEscape(error_).c_str());
    return buf;
}

}  // namespace rawrcam::session
