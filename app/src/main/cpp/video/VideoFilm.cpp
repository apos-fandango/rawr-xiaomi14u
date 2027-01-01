#include "video/VideoFilm.h"

#include "vulkan/VulkanDispatch.h"

#include <android/log.h>

#include <algorithm>
#include <cstring>
#include <exception>

#include "color/FilmExposure.h"
#include "vulkan/VulkanContext.h"

namespace rawrcam::video {
namespace {
constexpr const char* kTag = "RawrNativeVideo";
// The engine's size a side at each governor level (the engine records any size up to its own).
constexpr std::array<float, 4> kLevels{1.0f, 0.857f, 0.714f, 0.571f};

VkImageMemoryBarrier barrier(VkImage image, VkAccessFlags src, VkAccessFlags dst,
                             VkImageLayout from = VK_IMAGE_LAYOUT_GENERAL) {
    VkImageMemoryBarrier b{};
    b.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    b.oldLayout = from;
    b.newLayout = VK_IMAGE_LAYOUT_GENERAL;
    b.srcAccessMask = src;
    b.dstAccessMask = dst;
    b.srcQueueFamilyIndex = b.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    b.image = image;
    b.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    return b;
}
template <std::size_t N>
void place(VkCommandBuffer command, VkPipelineStageFlags from, VkPipelineStageFlags to,
           const std::array<VkImageMemoryBarrier, N>& barriers, uint32_t count = uint32_t(N)) {
    vkCmdPipelineBarrier(command, from, to, 0, 0, nullptr, 0, nullptr, count, barriers.data());
}
}  // namespace

void VideoFilm::set(std::shared_ptr<spektrafilm_native::SpektraFilm> engine, const spektrafilm_native::FilmLook& look,
                    uint32_t fps) {
    if (!engine) freeImages();
    engine_ = std::move(engine);
    look_ = look;
    frames_ = 0;
    filmed_.fill(false);
    budgetMs_ = 1000.0f / float(fps ? fps : 30u);
    level_ = calm_ = 0;
    skip_ = 30;  // the first second: the GPU's clock is still rising
    calmNeeded_ = 40;
    sinceUp_ = 1 << 20;
    windowMs_ = timingFilmMs_ = timingTotalMs_ = 0.0;
    windowFrames_ = timingFrames_ = 0;
}

void VideoFilm::freeImages() noexcept {
    const VkDevice device = context_.device();
    const bool any = std::any_of(out_.begin(), out_.end(), [](const auto& i) { return i.image != VK_NULL_HANDLE; });
    if (device && (any || scale_)) {
        (void)context_.waitIdle();
        for (auto* images : {&in_, &out_})
            for (auto& image : *images) rawrcam::vulkan::destroyOwnedImage(device, image);
    }
    in_ = {};
    out_ = {};
    imagesFor_ = {};
    scale_.reset();
    scaleFormat_ = VK_FORMAT_UNDEFINED;
}

VkExtent2D VideoFilm::size(VkExtent2D frame) const noexcept {
    const VkExtent2D full = videoFilmExtent(frame.width, frame.height, look_);
    if (level_ == 0) return full;
    const float k = kLevels[std::size_t(level_)];
    return {(uint32_t(float(full.width) * k) + 1u) & ~1u, (uint32_t(float(full.height) * k) + 1u) & ~1u};
}

void VideoFilm::collect(uint32_t slot, bool fresh, double filmMs, double totalMs) {
    if (slot >= kSlots) return;
    const bool counted = filmed_[slot] && fresh;
    filmed_[slot] = false;
    if (!counted) return;
    timingFilmMs_ += filmMs;
    timingTotalMs_ += totalMs;
    if (++timingFrames_ >= kTimingFrames) {
        __android_log_print(ANDROID_LOG_INFO, kTag, "VIDEO_FILM_TIMING frames=%u filmMs=%.2f totalMs=%.2f film=%ux%u level=%d",
                            timingFrames_, timingFilmMs_ / timingFrames_, timingTotalMs_ / timingFrames_, lastSize_.width,
                            lastSize_.height, level_);
        timingFilmMs_ = timingTotalMs_ = 0.0;
        timingFrames_ = 0;
    }
    if (skip_ > 0) {
        --skip_;
        return;
    }
    windowMs_ += totalMs;
    if (++windowFrames_ < 15u) return;
    const double average = windowMs_ / double(windowFrames_);
    windowMs_ = 0.0;
    windowFrames_ = 0;
    const int before = level_;
    if (sinceUp_ < (1 << 20)) ++sinceUp_;
    if (average > 0.93 * budgetMs_ && level_ + 1 < int(kLevels.size())) {
        ++level_;
        calm_ = 0;
        if (sinceUp_ <= 40) calmNeeded_ = std::min(calmNeeded_ * 2, 480);
    } else if (average < 0.66 * budgetMs_ && level_ > 0) {
        if (++calm_ >= calmNeeded_) {
            --level_;
            calm_ = 0;
            sinceUp_ = 0;
        }
    } else {
        calm_ = 0;
    }
    if (level_ != before) {
        skip_ = 6;  // the frames in flight still ran the previous size
        __android_log_print(ANDROID_LOG_INFO, kTag, "VIDEO_FILM_GOVERNOR level=%d was=%d avgMs=%.2f budgetMs=%.2f wait=%d",
                            level_, before, average, double(budgetMs_), calmNeeded_);
    }
}

bool VideoFilm::run(VkCommandBuffer command, uint32_t slot, VkImageView input, VkImageView output, VkExtent2D size,
                    const std::array<float, 9>& cameraToLinearSrgb, const tonemap::TonemapParams& params) {
    if (!engine_ || slot >= kSlots) return false;
    spektrafilm_native::SpektraFilmRecordInfo info{};
    info.commandBuffer = command;
    info.input = {input, VK_FORMAT_R16G16B16A16_SFLOAT, VK_IMAGE_LAYOUT_GENERAL, size.width, size.height};
    info.output = {output, VK_FORMAT_R16G16B16A16_SFLOAT, VK_IMAGE_LAYOUT_GENERAL, size.width, size.height};
    info.frameSlot = slot;
    info.look = look_;
    // Realtime diffusion: components blurred on 1/4 and (the widest) 1/16 images, merged at a sigma ratio of 0.3 (about
    // 1% error in the glow's profile), one full-size resolve.
    info.diffusionReducedScale = 4u;
    info.diffusionClusterRatio = 0.3f;
    info.diffusionDownsampleBias = 4.0f;
    // New grain on every frame: the engine's seed is floor(time * 24), one step per filmed frame.
    info.look.grainAnimate = true;
    info.timeSec = (double(frames_) + 0.5) / 24.0;
    info.look.filmExposureEv = rawrcam::color::filmExposureEv(look_, params.aePostGain, params.exposureEV);
    info.adaptiveTone = {params.adaptiveTone.liftEv, params.adaptiveTone.keyEv, params.adaptiveTone.highlightEv,
                         params.aePostGain};
    static_assert(sizeof(info.sensorToLinearSrgb) == sizeof(cameraToLinearSrgb), "sensor matrix size mismatch");
    std::memcpy(info.sensorToLinearSrgb, cameraToLinearSrgb.data(), sizeof(info.sensorToLinearSrgb));
    try {
        engine_->record(info);
    } catch (const std::exception& error) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "VIDEO_FILM_FALLBACK error=%s", error.what());
        return false;
    }
    lastSize_ = size;
    filmed_[slot] = true;
    ++frames_;
    return true;
}

bool VideoFilm::recordFull(VkCommandBuffer command, uint32_t slot, VkImageView input, const Target& target,
                           const std::array<float, 9>& cameraToLinearSrgb, const tonemap::TonemapParams& params) {
    const bool tenBit = target.format == VK_FORMAT_A2B10G10R10_UNORM_PACK32;
    if (!engine_ || slot >= kSlots || (!tenBit && target.format != VK_FORMAT_R8G8B8A8_UNORM)) return false;
    const VkExtent2D frame = target.extent;
    const VkDevice device = context_.device();
    const VkExtent2D full = videoFilmExtent(frame.width, frame.height, look_);
    bool fresh = false;
    if (imagesFor_.width != frame.width || imagesFor_.height != frame.height || scaleFormat_ != target.format) {
        freeImages();
        try {
            for (uint32_t i = 0; i < kSlots; ++i) {
                in_[i] = rawrcam::vulkan::createOwnedImage(context_.physicalDevice(), device, full.width, full.height,
                                                           VK_FORMAT_R16G16B16A16_SFLOAT, VK_IMAGE_USAGE_STORAGE_BIT);
                out_[i] = rawrcam::vulkan::createOwnedImage(
                    context_.physicalDevice(), device, full.width, full.height, VK_FORMAT_R16G16B16A16_SFLOAT,
                    VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
            }
            scale_ = std::make_unique<VideoFilmScale>(device, tenBit);
        } catch (const std::exception& error) {
            __android_log_print(ANDROID_LOG_WARN, kTag, "VIDEO_FILM_FALLBACK error=%s", error.what());
            freeImages();
            engine_.reset();  // the take goes on without the film
            return false;
        }
        imagesFor_ = frame;
        scaleFormat_ = target.format;
        fresh = true;
    }
    if (fresh) {
        std::array<VkImageMemoryBarrier, 2 * kSlots> init{};
        for (uint32_t i = 0; i < kSlots; ++i) {
            init[2 * i] = barrier(in_[i].image, 0, VK_ACCESS_SHADER_WRITE_BIT, VK_IMAGE_LAYOUT_UNDEFINED);
            init[2 * i + 1] = barrier(out_[i].image, 0, VK_ACCESS_SHADER_WRITE_BIT, VK_IMAGE_LAYOUT_UNDEFINED);
        }
        place(command, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, init);
    } else {
        // The slot's previous frame read both.
        place(command, VK_PIPELINE_STAGE_TRANSFER_BIT | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
              VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
              std::array<VkImageMemoryBarrier, 2>{
                  barrier(in_[slot].image, VK_ACCESS_SHADER_READ_BIT, VK_ACCESS_SHADER_WRITE_BIT),
                  barrier(out_[slot].image, VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_READ_BIT,
                          VK_ACCESS_SHADER_WRITE_BIT)});
    }
    const VkExtent2D now = size(frame);
    scale_->recordDown(command, slot, input, in_[slot].view, frame.width, frame.height, now.width, now.height);
    place(command, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
          std::array<VkImageMemoryBarrier, 1>{
              barrier(in_[slot].image, VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT)});
    if (!run(command, slot, in_[slot].view, out_[slot].view, now, cameraToLinearSrgb, params)) return false;
    place(command, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
          VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
          std::array<VkImageMemoryBarrier, 1>{barrier(out_[slot].image, VK_ACCESS_SHADER_WRITE_BIT,
                                                      VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_READ_BIT)});
    scale_->recordUp(command, slot, input, in_[slot].view, out_[slot].view, target.view, frame.width, frame.height,
                     now.width, now.height);
    std::array<VkImageMemoryBarrier, 2> done{
        barrier(target.image, VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT),
        barrier(target.monitor, VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_TRANSFER_WRITE_BIT)};
    place(command, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
          VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT, done, target.monitor ? 2u : 1u);
    if (target.monitor) {
        // The viewfinder's picture: the film frame itself, scaled.
        VkImageBlit blit{};
        blit.srcSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
        blit.srcOffsets[1] = {int32_t(now.width), int32_t(now.height), 1};
        blit.dstSubresource = blit.srcSubresource;
        blit.dstOffsets[1] = {int32_t(target.monitorExtent.width), int32_t(target.monitorExtent.height), 1};
        vkCmdBlitImage(command, out_[slot].image, VK_IMAGE_LAYOUT_GENERAL, target.monitor, VK_IMAGE_LAYOUT_GENERAL, 1,
                       &blit, VK_FILTER_LINEAR);
        place(command, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
              std::array<VkImageMemoryBarrier, 1>{
                  barrier(target.monitor, VK_ACCESS_TRANSFER_WRITE_BIT, VK_ACCESS_SHADER_WRITE_BIT)});
    }
    return true;
}

}  // namespace rawrcam::video
