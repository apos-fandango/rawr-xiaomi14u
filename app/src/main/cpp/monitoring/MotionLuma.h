#pragma once
// X14U movement-aware shutter (Dec 25): a 320-wide 8-bit brightness picture of a viewfinder frame, made by one small
// compute pass beside the light meter and read back with it. Only while BALANCE > Motion is on. (The camera's own small
// companion stream could give one, but produced on every frame it holds the capture results a frame behind.)
#include <vulkan/vulkan.h>

#include <array>
#include <cstdint>
#include <vector>

#include "imaging/FrameLimits.h"

namespace rawrcam::monitoring {

struct MotionPicture {
    std::vector<std::uint8_t> luma;
    int width = 0, height = 0;
};

class MotionLuma final {
   public:
    MotionLuma() = default;
    ~MotionLuma() { reset(); }
    MotionLuma(const MotionLuma&) = delete;
    MotionLuma& operator=(const MotionLuma&) = delete;

    static constexpr std::uint32_t kWidth = 320, kMaxHeight = 320;

    void initialize(VkPhysicalDevice physicalDevice, VkDevice device) noexcept;
    void reset() noexcept;
    // linearView: rgba16f, GENERAL, already readable by compute. Builds its pipeline at the first call; if that fails
    // it stays off.
    void record(VkCommandBuffer command, std::uint32_t frameSlot, VkImageView linearView, std::uint32_t width,
                std::uint32_t height, const std::array<float, 3>& lumaWeights, float whiteLuma) noexcept;
    void discard(std::uint32_t frameSlot) noexcept;
    // The slot's picture once its frame is done; false: none was made.
    bool consume(std::uint32_t frameSlot, MotionPicture& out);

   private:
    bool build();
    struct Slot {
        VkBuffer buffer = VK_NULL_HANDLE;
        VkDeviceMemory memory = VK_NULL_HANDLE;
        void* mapped = nullptr;
        VkDescriptorSet set = VK_NULL_HANDLE;
        VkImageView view = VK_NULL_HANDLE;
        std::uint32_t height = 0;
        bool recorded = false;
    };
    VkPhysicalDevice physicalDevice_ = VK_NULL_HANDLE;
    VkDevice device_ = VK_NULL_HANDLE;
    VkDescriptorSetLayout setLayout_ = VK_NULL_HANDLE;
    VkPipelineLayout layout_ = VK_NULL_HANDLE;
    VkPipeline pipeline_ = VK_NULL_HANDLE;
    VkDescriptorPool pool_ = VK_NULL_HANDLE;
    bool coherent_ = true;
    bool failed_ = false;
    std::array<Slot, imaging::kRealtimeFramesInFlight> slots_{};
};

}  // namespace rawrcam::monitoring
