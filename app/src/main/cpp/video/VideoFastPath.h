#pragma once
#include <vulkan/vulkan.h>

#include <algorithm>
#include <array>
#include <cstdint>
#include <functional>
#include <memory>

#include <tonemap/TonemapEngine.h>

#include "imaging/FrameLimits.h"
#include "video_pipeline/VideoDemosaic.h"
#include "vulkan/ImageResources.h"

namespace rawrcam::video {

// 17U fast recording path (fork-owned): RAW -> P010 encoder buffer in one
// dispatch, with the render baked into a small per-frame LUT by the regular
// video tonemap (an RGBA16F engine instance). Replaces demosaic, WB, tonemap
// and the YUV pack for frames that need none of the neighbourhood stages
// (highlight reconstruction, denoise, defringe, FCC, distortion, DCP).
class VideoFastPath final {
   public:
    static constexpr uint32_t kLutSize = 65;
    static constexpr uint32_t kSlots = rawrcam::imaging::kRealtimeFramesInFlight;

    // tenBit: P010 encoder input, otherwise NV12.
    VideoFastPath(VkPhysicalDevice physical, VkDevice device, uint32_t width, uint32_t height, bool tenBit);
    ~VideoFastPath();
    VideoFastPath(const VideoFastPath&) = delete;
    VideoFastPath& operator=(const VideoFastPath&) = delete;

    struct EncoderTarget {
        VkBuffer buffer = VK_NULL_HANDLE;
        uint32_t yOffsetWords = 0, yStrideWords = 0, cOffsetWords = 0, cStrideWords = 0, swapUV = 0;
    };
    // X14U (Jan 1, from Paulo's 36a35cb6 and bb57d258): what the pass does through a small linear image of the frame (the
    // RAW binned per colour, white balanced; RGBA16F, GENERAL, its alpha to be left alone). Both hooks record into the
    // command buffer and may bind their own pipelines; barriers before and after them are this class's.
    // Local tone: [run] filters that image in place and the RAW -> YUV pass gives each pixel the gain found there.
    // [luma]: camera colour -> the filter's luminance. Without film the image is a quarter of the frame a side.
    struct LocalTonePass {
        std::array<float, 3> luma{};
        std::function<void(VkCommandBuffer, VkImage, VkImageView, uint32_t width, uint32_t height)> run;
    };
    // Film: the image is [width] x [height]; [edit] (optional) is a DCP profile on it, ahead of Local tone; [run] has the
    // Spektrafilm engine film it (false: nothing recorded, the slot's previous film frame stays). The RAW -> YUV pass
    // then gives each pixel the film's colour and tone with its own luminance detail, in place of the tone LUT.
    struct FilmPass {
        uint32_t width = 0, height = 0;
        bool recoloured = false;  // a step before the film moves the small image's colours (the profile, Dehaze)
        std::function<void(VkCommandBuffer, VkImageView, uint32_t width, uint32_t height)> edit;
        std::function<bool(VkCommandBuffer, uint32_t slot, VkImageView input, VkImageView output)> run;
    };
    bool localToneAvailable() const noexcept { return lowPipeline_ != VK_NULL_HANDLE; }
    bool filmAvailable() const noexcept { return lowPipeline_ != VK_NULL_HANDLE && filmPipeline_ != VK_NULL_HANDLE; }
    // `tone` carries the frame's matrix, params and highlight tap; its command
    // buffer, input, output, monitor and slot are filled in here.
    void record(VkCommandBuffer command, uint32_t frameSlot, const VideoDemosaic::Frame& frame,
                const VideoDemosaic& geometry, tonemap::TonemapEngine& bake, tonemap::TonemapRecordInfo tone,
                const EncoderTarget& target, uint32_t queueFamily, VkImageView monitorView, bool monitorEnabled, VkQueryPool stagePool,
                int32_t shiftX = 0, int32_t shiftY = 0, bool meter = false,
                const LocalTonePass* localTone = nullptr, const FilmPass* film = nullptr);

    // X14U (Dec 21, after Paulo's 36a35cb6): the scene meter's image for [slot] (auto exposure while recording),
    // written by record() with [meter]: a quarter-size linear camera-colour image (RGBA16F, GENERAL, ready for
    // compute reads), every other 2x2 cell's average as the full path's demosaic stores it.
    struct MeterImage {
        VkImageView view = VK_NULL_HANDLE;
        uint32_t width = 0, height = 0;
    };
    MeterImage meterImage(uint32_t slot) const noexcept {
        if (slot >= kSlots || meter_[slot].view == VK_NULL_HANDLE) return {};
        return {meter_[slot].view, meterWidth(), meterHeight()};
    }

   private:
    struct HostBuffer {
        VkBuffer buffer = VK_NULL_HANDLE;
        VkDeviceMemory memory = VK_NULL_HANDLE;
        void* mapped = nullptr;
    };
    HostBuffer makeHostBuffer(VkDeviceSize bytes, VkBufferUsageFlags usage);
    void destroyHostBuffer(HostBuffer& buffer) noexcept;
    void destroy() noexcept;

    VkPhysicalDevice physical_ = VK_NULL_HANDLE;
    VkDevice device_ = VK_NULL_HANDLE;
    uint32_t width_ = 0, height_ = 0;
    float shaperC_ = 0.0f, shaperLog2C_ = 0.0f, shaperScale_ = 0.0f;

    rawrcam::vulkan::OwnedImage grid_{};        // bake input: shaper grid, n x n*n RGBA16F
    rawrcam::vulkan::OwnedImage lut_{};         // bake output, sampled by the fused pass
    rawrcam::vulkan::OwnedImage bakeMonitor_{};  // unused monitor target the engine requires
    rawrcam::vulkan::OwnedImage dummyRaw_{};
    std::array<rawrcam::vulkan::OwnedImage, kSlots> meter_{};
    uint32_t meterWidth() const noexcept { return std::max(1u, (width_ / 2u + 1u) / 2u); }
    uint32_t meterHeight() const noexcept { return std::max(1u, (height_ / 2u + 1u) / 2u); }
    HostBuffer gridUpload_{};
    bool imagesInitialized_ = false;
    VkSampler sampler_ = VK_NULL_HANDLE;

    VkDescriptorSetLayout setLayout_ = VK_NULL_HANDLE;
    VkPipelineLayout pipelineLayout_ = VK_NULL_HANDLE;
    VkPipeline pipeline_ = VK_NULL_HANDLE;
    VkPipeline filmPipeline_ = VK_NULL_HANDLE;  // the same pass with the film sampled in place of the LUT
    VkPipeline lowPipeline_ = VK_NULL_HANDLE;   // RAW -> the small linear image
    // Per frame slot, made on first use and again when the size asked for changes (the film's, with its governor): the
    // slot's previous frame has finished by then.
    struct SlotImage {
        rawrcam::vulkan::OwnedImage image{};
        uint32_t width = 0, height = 0;
    };
    std::array<SlotImage, kSlots> low_{}, filmed_{};
    void readySlotImage(VkCommandBuffer command, SlotImage& slot, uint32_t width, uint32_t height);
    VkDescriptorPool pool_ = VK_NULL_HANDLE;
    std::array<VkDescriptorSet, kSlots> sets_{};
    std::array<HostBuffer, kSlots> params_{};
    std::array<HostBuffer, kSlots> lsc_{};
};
}  // namespace rawrcam::video
