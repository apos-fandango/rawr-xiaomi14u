#pragma once
#include <spektrafilm/SpektraFilm.h>
#include <tonemap/TonemapEngine.h>
#include <vulkan/vulkan.h>

#include <array>
#include <cstdint>
#include <memory>

#include "imaging/FrameLimits.h"
#include "video/VideoFilmScale.h"
#include "vulkan/ImageResources.h"

namespace rawrcam::vulkan {
class VulkanContext;
}

namespace rawrcam::video {

// X14U (Jan 1, 2027): film in video, from Paulo Gonçalves' utalpt/rawr xiaomi-17u (36a35cb6), taken out of his recorder
// into a class of its own. The Spektrafilm engine films a small image of each frame (about 960x540, VideoFilmScale.h)
// and the film is laid on the full frame with each pixel's own detail: inside the one-pass fast path for 4K and Open
// Gate (VideoFastPath's FilmPass), through VideoFilmScale after the full path's stages for 1080p ([recordFull]).
//
// The governor: when a take's GPU time nears the frame's budget the engine films a step smaller, and a step larger
// again once there has been room for a while. In a recording the grain is new on every frame.
class VideoFilm final {
   public:
    explicit VideoFilm(vulkan::VulkanContext& context) : context_(context) {}
    ~VideoFilm() { freeImages(); }
    VideoFilm(const VideoFilm&) = delete;
    VideoFilm& operator=(const VideoFilm&) = delete;

    // The take's engine and look (already limited, videoFilmLook); null ends it. No frame may be in flight.
    void set(std::shared_ptr<spektrafilm_native::SpektraFilm> engine, const spektrafilm_native::FilmLook& look,
             uint32_t fps);
    bool on() const noexcept { return engine_ != nullptr; }
    const spektrafilm_native::FilmLook& look() const noexcept { return look_; }

    // The slot's previous frame has finished: its film and whole GPU time (the governor, VIDEO_FILM_TIMING). Called
    // for every recorded frame before the slot is used again; [fresh]: its timestamps were read.
    void collect(uint32_t slot, bool fresh, double filmMs, double totalMs);
    // The size the next frame is filmed at.
    VkExtent2D size(VkExtent2D frame) const noexcept;
    // The engine on one frame: [input] (camera-linear, white-balanced RGBA16F) to [output] (RGBA16F), both [size],
    // GENERAL. False when it could not record (logged).
    bool run(VkCommandBuffer command, uint32_t slot, VkImageView input, VkImageView output, VkExtent2D size,
             const std::array<float, 9>& cameraToLinearSrgb, const tonemap::TonemapParams& params);

    struct Target {
        VkImage image = VK_NULL_HANDLE;
        VkImageView view = VK_NULL_HANDLE;
        VkFormat format = VK_FORMAT_UNDEFINED;
        VkExtent2D extent{};
        VkImage monitor = VK_NULL_HANDLE;  // null: no viewfinder picture wanted
        VkExtent2D monitorExtent{};
    };
    // The full path: [input] is the finished linear frame; writes [target]'s image (RGBA8 or RGB10A2) in the tonemap's
    // place. False when it can't (the caller's tonemap then renders the frame).
    bool recordFull(VkCommandBuffer command, uint32_t slot, VkImageView input, const Target& target,
                    const std::array<float, 9>& cameraToLinearSrgb, const tonemap::TonemapParams& params);

   private:
    static constexpr uint32_t kSlots = rawrcam::imaging::kRealtimeFramesInFlight;
    static constexpr uint32_t kTimingFrames = 300;  // 10 s at 30 fps
    void freeImages() noexcept;

    vulkan::VulkanContext& context_;
    std::shared_ptr<spektrafilm_native::SpektraFilm> engine_;
    spektrafilm_native::FilmLook look_{};
    uint64_t frames_ = 0;
    std::array<bool, kSlots> filmed_{};  // the slot's last frame ran the film

    // Governor: windows of 15 frames; over 93% of the budget one step smaller, under 66% for [calmNeeded_] windows one
    // step larger (a step larger undone within 20 s doubles that wait).
    float budgetMs_ = 33.3f;
    int level_ = 0, skip_ = 0, calm_ = 0, calmNeeded_ = 40, sinceUp_ = 1 << 20;
    double windowMs_ = 0.0;
    uint32_t windowFrames_ = 0;
    double timingFilmMs_ = 0.0, timingTotalMs_ = 0.0;
    uint32_t timingFrames_ = 0;
    VkExtent2D lastSize_{};

    // Full path: the reduced input and its film per slot, and the way down and back up.
    std::array<rawrcam::vulkan::OwnedImage, kSlots> in_{}, out_{};
    VkExtent2D imagesFor_{};
    VkFormat scaleFormat_ = VK_FORMAT_UNDEFINED;
    std::unique_ptr<VideoFilmScale> scale_;
};

}  // namespace rawrcam::video
