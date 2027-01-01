#include "develop/render/DynamicRangeStage.h"
#include "pipeline/ViewfinderFrameCounter.h"

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <exception>

#include <cstdio>
#include <cstring>
#include <string>

#ifdef __ANDROID__
#include <android/log.h>
#include <sys/system_properties.h>
#endif

namespace rawrcam::develop::rendered {
namespace lt = rawr::local_tone;

lt::LlfConfig dynamicRangeConfig() noexcept {
    lt::LlfConfig config{};
    config.baseLevel = 2;
    return config;
}

namespace {
// Where the sensor clips, in stops over the picture's white (the luminance weights carry the render gain).
float sensorClipEv(const std::array<float, 3>& luma) noexcept {
    const float white = luma[0] + luma[1] + luma[2];
    return std::isfinite(white) && white > 0.0f ? std::log2(white) : 0.0f;
}
}  // namespace

tonemap_integration::LookDynamicRange holdWhereUseful(tonemap_integration::LookDynamicRange dr,
                                                      const std::array<float, 3>& luma) noexcept {
    dr.hold = dr.hold && sensorClipEv(luma) > lt::kHoldOver;
    return dr;
}

lt::LlfParams llfParams(const tonemap_integration::LookDynamicRange& dr, const std::array<float, 3>& luma) noexcept {
    lt::LlfParams p{};
    p.autoRange = dr.target > 0.0f;
    p.target = dr.target > 0.0f ? dr.target : p.target;
    p.shadows = dr.shadows;
    p.highlights = dr.highlights;
    p.detail = dr.detail;
    p.hold = dr.hold;
    p.clipEv = sensorClipEv(luma);
    return p;
}

lt::DehazeParams dehazeParams(const tonemap_integration::LookDynamicRange& dr) noexcept {
    lt::DehazeParams p{};
    p.strength = dr.dehazeStrength;
    p.distance = dr.dehazeDistance;
    p.exposure = 1.0f;  // stored = white-balanced camera RGB, sensor white 1: the scale darktable's estimate sees
    return p;
}

std::array<float, 3> dynamicRangeLuma(const std::array<float, 9>& m, float renderGain) noexcept {
    const float gain = std::isfinite(renderGain) && renderGain > 0.0f ? renderGain : 1.0f;
    std::array<float, 3> out{};
    for (int c = 0; c < 3; ++c) {  // column c of the column-major matrix: camera channel c in AP1
        float y = 0.0f;
        for (int k = 0; k < 3; ++k) y += lt::kAp1Luma[std::size_t(k)] * m[std::size_t(c * 3 + k)];
        out[std::size_t(c)] = y * gain;
    }
    return out;
}

DynamicRangeStage::DynamicRangeStage(const rawr::vk::GpuContext& gpu, std::uint32_t slots, Diagnostic diagnostic)
    : gpu_(gpu),
      slotCount_(std::clamp<std::uint32_t>(slots, 1u, lt::LocalLaplacianProcessor::kMaxSlots)),
      diagnostic_(std::move(diagnostic)),
      slots_(slotCount_) {
#ifdef __ANDROID__
    // X14U (Dec 22, user: a Rextone REF picture showed the same breakage): single-slot instances (photos, the DNG
    // renderer and its preview) take the same switch; fp32 by default there too.
    {
        char value[PROP_VALUE_MAX] = {};
        if (__system_property_get("debug.rawr.llf_vf", value) > 0 && value[0] >= '0' && value[0] <= '9')
            liveMode_ = std::clamp(std::atoi(value), 0, 4);
        if (diagnostic_)
            diagnostic_("DYNAMIC_RANGE_LIVE_MODE llf_vf=" + std::to_string(liveMode_) + " slots=" + std::to_string(slotCount_));
    }
    live_ = slotCount_ > 1;
    if (live_) {
        char value[PROP_VALUE_MAX] = {};
        if (__system_property_get("debug.rawr.llf_base", value) > 0 && value[0] >= '1' && value[0] <= '3')
            baseLevel_ = std::uint32_t(value[0] - '0');
        char idle[PROP_VALUE_MAX] = {};
        if (__system_property_get("debug.rawr.llf_idle", idle) > 0 && idle[0] == '0') idleSkip_ = false;
        VkPhysicalDeviceProperties props{};
        vkGetPhysicalDeviceProperties(gpu_.physicalDevice, &props);
        timestampNs_ = props.limits.timestampPeriod;
        if (props.limits.timestampComputeAndGraphics) {
            VkQueryPoolCreateInfo qi{};
            qi.sType = VK_STRUCTURE_TYPE_QUERY_POOL_CREATE_INFO;
            qi.queryType = VK_QUERY_TYPE_TIMESTAMP;
            qi.queryCount = kPhaseQueries * slotCount_;
            if (vkCreateQueryPool(gpu_.device, &qi, nullptr, &timing_) != VK_SUCCESS) timing_ = VK_NULL_HANDLE;
        }
        phaseNames_.assign(slotCount_, {});
        __android_log_print(ANDROID_LOG_INFO, "RawrCamNative", "LLF_LIVE_CONFIG base=%u llf_vf=%d slots=%u timing=%d idle=%d",
                            baseLevel_, liveMode_, slotCount_, timing_ != VK_NULL_HANDLE ? 1 : 0, idleSkip_ ? 1 : 0);
    }
#else
    liveMode_ = 1;
#endif
}

DynamicRangeStage::~DynamicRangeStage() {
    if (timing_) vkDestroyQueryPool(gpu_.device, timing_, nullptr);
}

void DynamicRangeStage::timeBegin(VkCommandBuffer cmd, std::uint32_t slot) {
    if (!timing_ || slot >= slotCount_) return;
    timeCollect(slot);
    vkCmdResetQueryPool(cmd, timing_, slot * kPhaseQueries, kPhaseQueries);
    vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, timing_, slot * kPhaseQueries);
    phaseNames_[slot].assign(1, "start");
}

VkCommandBuffer DynamicRangeStage::timePhase(VkCommandBuffer cmd, std::uint32_t slot, const char* phase) {
    if (!timing_ || slot >= slotCount_ || phaseNames_[slot].empty() || phaseNames_[slot].size() >= kPhaseQueries) return cmd;
    vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, timing_,
                        slot * kPhaseQueries + std::uint32_t(phaseNames_[slot].size()));
    phaseNames_[slot].push_back(phase);
    return cmd;
}

// The slot's previous frame finished (its fence was waited before this record): its timestamps are readable.
void DynamicRangeStage::timeCollect(std::uint32_t slot) {
    auto& names = phaseNames_[slot];
    if (names.empty()) return;
    // A frame with no phases (idle) counts too, so the averages are per viewfinder frame.
    std::uint64_t stamps[kPhaseQueries] = {};
    const auto n = std::uint32_t(names.size());
    if (n > 1 && vkGetQueryPoolResults(gpu_.device, timing_, slot * kPhaseQueries, n, sizeof(stamps), stamps,
                                       sizeof(std::uint64_t), VK_QUERY_RESULT_64_BIT) != VK_SUCCESS) {
        names.clear();
        return;
    }
    for (std::uint32_t i = 1; i < n; ++i) {
        const double ms = double(stamps[i] - stamps[i - 1]) * timestampNs_ / 1e6;
        auto it = std::find_if(phaseMs_.begin(), phaseMs_.end(), [&](const auto& p) { return std::strcmp(p.first, names[i]) == 0; });
        if (it == phaseMs_.end()) phaseMs_.emplace_back(names[i], ms);
        else it->second += ms;
    }
    names.clear();
    if (++timedFrames_ < 120) return;
    std::string line = "LLF_GPU_PHASES base=" + std::to_string(baseLevel_) + " idle=" + (skipNow_ ? "1" : "0") +
                       " frames=" + std::to_string(timedFrames_);
    double total = 0;
    for (const auto& [name, ms] : phaseMs_) {
        char part[48];
        std::snprintf(part, sizeof(part), " %s=%.3fms", name, ms / timedFrames_);
        line += part;
        total += ms;
    }
    char end[32];
    std::snprintf(end, sizeof(end), " total=%.3fms", total / timedFrames_);
    line += end;
#ifdef __ANDROID__
    __android_log_print(ANDROID_LOG_INFO, "RawrCamNative", "%s", line.c_str());
#endif
    phaseMs_.clear();
    timedFrames_ = 0;
}

bool DynamicRangeStage::ensure() {
    if (llf_ && dehaze_) return true;
    if (unavailable_) return false;
    try {
        auto config = dynamicRangeConfig();
        if (live_) config.baseLevel = baseLevel_;
        config.halfPyramid = !(liveMode_ == 2 || liveMode_ == 4);
        config.fullBarriers = liveMode_ == 3 || liveMode_ == 4;
        llf_ = std::make_unique<lt::LocalLaplacianProcessor>(gpu_, config, slotCount_);
        dehaze_ = std::make_unique<lt::DehazeProcessor>(gpu_, slotCount_);
        return true;
    } catch (const std::exception& e) {
        llf_.reset();
        dehaze_.reset();
        unavailable_ = true;  // the render goes on without the stage
        if (diagnostic_) diagnostic_(std::string("DYNAMIC_RANGE_UNAVAILABLE error=") + e.what());
        return false;
    }
}

void DynamicRangeStage::barrier(VkCommandBuffer cmd) {
    // Earlier passes (RAW develop, post-demosaic, DCP) wrote the images.
    VkMemoryBarrier written{};
    written.sType = VK_STRUCTURE_TYPE_MEMORY_BARRIER;
    written.srcAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT;
    written.dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT;
    vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                         VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, 1, &written, 0, nullptr, 0, nullptr);
}

void DynamicRangeStage::skip(std::uint32_t slot) noexcept {
    if (slot < slots_.size()) slots_[slot].analysed = false;
    filter_.reset();  // a frame without the stage: the next statistics start a new history
}

DynamicRangeRecord DynamicRangeStage::recordRealtime(VkCommandBuffer cmd, std::uint32_t slot,
                                                     const DynamicRangeTargets& targets,
                                                     const std::array<float, 3>& luma,
                                                     const tonemap_integration::LookDynamicRange& settings) {
    const auto dr = holdWhereUseful(settings, luma);
    DynamicRangeRecord out{};
    if (slot >= slots_.size()) return out;
    auto& state = slots_[slot];
    if (!cmd || !targets.first.view || !dr.active() || !ensure()) {
        state.analysed = false;
        filter_.reset();
        return out;
    }
    // X14U: debug.rawr.llf_vf 0 leaves live Local tone out (Dehaze still applies on its own below).
    const bool filter = dr.localLaplacian() && liveMode_ != 0;
    const auto params = llfParams(dr, luma);
    // The slot's previous frame completed (its fence was waited before this record): its statistics are readable.
    bool havePlan = false;
    if (filter && state.analysed && state.width == targets.width && state.height == targets.height) {
        const auto raw = llf_->readStats(slot);
        if (raw.valid) {
            const auto now = std::chrono::steady_clock::now();
            const float dt = std::chrono::duration<float>(now - lastPlan_).count();
            lastPlan_ = now;
            // The first statistics after a reset start the filter (it ignores dt then).
            out.stats = filter_.update(raw, std::clamp(dt, 1.0f / 240.0f, 0.25f));
            out.plan = lt::llfPlan(out.stats, params);
            havePlan = true;
            lastIdentity_ = lt::llfPlanIsIdentity(out.plan);
        } else {
            filter_.reset();
            out.stats = raw;
        }
    }
    if (filter && !havePlan && targets.seed.valid) {
        lastPlan_ = std::chrono::steady_clock::now();
        out.stats = filter_.update(targets.seed, 1.0f / 240.0f);
        out.plan = lt::llfPlan(out.stats, params);
        havePlan = true;
        lastIdentity_ = lt::llfPlanIsIdentity(out.plan);
    }
    barrier(cmd);
    timeBegin(cmd, slot);
    const lt::LlfPhaseHook hook = [this, slot](VkCommandBuffer c, const char* phase) { return timePhase(c, slot, phase); };
    lt::DehazeView view{};
    if (dr.dehaze() &&
        dehaze_->recordEstimate(cmd, targets.width, targets.height, targets.first, dehazeParams(dr), slot)) {
        view = dehaze_->view(slot);
        out.dehaze = true;
    }
    if (state.width != targets.width || state.height != targets.height) filter_.reset();
    state = {targets.width, targets.height, false};
    // Idle: nothing to compress last time and no Dehaze, so one frame in three measures (the next frame on that slot
    // reads the result). Counted by frame, not slot: the viewfinder reuses slot 0 almost always (user's bench, Dec 22).
    const int skipOverride = ::rawrcam::pipeline::gLlfIdleSkipOverride.load(std::memory_order_relaxed);
    skipNow_ = skipOverride < 0 ? idleSkip_ : skipOverride != 0;
    bool idle = false;
    if (live_ && skipNow_ && lastIdentity_ && !out.dehaze)
        idle = (++idleFrames_ % 3u) != 0u;
    else
        idleFrames_ = 0;
    if (filter && idle) out.identity = true;
    if (filter && !idle) {
        lt::LlfAnalyseInfo analyse{};
        analyse.commandBuffer = cmd;
        analyse.width = targets.width;
        analyse.height = targets.height;
        analyse.image = targets.first;
        analyse.luma = luma;
        analyse.dehaze = out.dehaze ? &view : nullptr;
        analyse.slot = slot;
        if (timing_) analyse.hook = hook;
        out.analysed = state.analysed = llf_->recordAnalyse(analyse);
        out.identity = out.analysed && havePlan && lt::llfPlanIsIdentity(out.plan);
        if (out.analysed && havePlan && !out.identity) {
            lt::LlfApplyInfo apply{};
            apply.commandBuffer = cmd;
            apply.width = targets.width;
            apply.height = targets.height;
            apply.target = targets.first;
            apply.secondTarget = targets.second;
            apply.plan = out.plan;
            apply.dehaze = analyse.dehaze;
            apply.slot = slot;
            if (timing_) apply.hook = hook;
            out.applied = llf_->recordApply(apply);
        }
    }
    // Dynamic Range off (or no plan yet): the recovery on its own.
    if (out.dehaze && !out.applied)
        out.dehaze = dehaze_->recordApply(cmd, targets.first, slot, VK_NULL_HANDLE, targets.second);
    return out;
}

DynamicRangeRecord DynamicRangeStage::recordStill(VkCommandBuffer cmd,
                                                  const std::function<VkCommandBuffer()>& submitAndRestart,
                                                  const DynamicRangeTargets& targets, const std::array<float, 3>& luma,
                                                  const tonemap_integration::LookDynamicRange& settings) {
    const auto dr = holdWhereUseful(settings, luma);
    DynamicRangeRecord out{};
    if (!cmd || !targets.first.view || !dr.active() || !ensure()) return out;
    barrier(cmd);
    lt::DehazeView view{};
    if (dr.dehaze() && dehaze_->recordEstimate(cmd, targets.width, targets.height, targets.first, dehazeParams(dr))) {
        view = dehaze_->view();
        out.dehaze = true;
    }
    if (dr.localLaplacian()) {
        lt::LlfAnalyseInfo analyse{};
        analyse.commandBuffer = cmd;
        analyse.width = targets.width;
        analyse.height = targets.height;
        analyse.image = targets.first;
        analyse.luma = luma;
        analyse.dehaze = out.dehaze ? &view : nullptr;
        out.analysed = llf_->recordAnalyse(analyse);
        if (out.analysed) {
            cmd = submitAndRestart();  // the statistics are read on the host
            out.stats = llf_->readStats();
            if (out.stats.valid) {
                out.plan = lt::llfPlan(out.stats, llfParams(dr, luma));
                out.identity = lt::llfPlanIsIdentity(out.plan);
            }
            if (out.stats.valid && !out.identity) {
                lt::LlfApplyInfo apply{};
                apply.commandBuffer = cmd;
                apply.width = targets.width;
                apply.height = targets.height;
                apply.target = targets.first;
                apply.secondTarget = targets.second;
                apply.plan = out.plan;
                apply.dehaze = analyse.dehaze;
                out.applied = llf_->recordApply(apply);
            }
        }
    }
    if (out.dehaze && !out.applied) out.dehaze = dehaze_->recordApply(cmd, targets.first, 0, VK_NULL_HANDLE, targets.second);
    return out;
}

std::uint64_t DynamicRangeStage::deviceBytes() const {
    std::uint64_t bytes = 0;
    for (std::uint32_t s = 0; s < slotCount_; ++s) {
        if (llf_) bytes += llf_->deviceBytes(s);
        if (dehaze_) bytes += dehaze_->deviceBytes(s);
    }
    return bytes;
}

void DynamicRangeStage::releaseScratch() noexcept {
    if (llf_) llf_->releaseScratch();
    if (dehaze_) dehaze_->releaseScratch();
    for (auto& s : slots_) s = {};
}

}  // namespace rawrcam::develop::rendered
