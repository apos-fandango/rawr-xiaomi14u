#include "monitoring/MotionLuma.h"

#include <algorithm>
#include <cstring>
#include <stdexcept>

#include "motion_luma.h"
#include "vulkan/HostMemory.h"

namespace rawrcam::monitoring {
namespace {
struct Push {
    std::uint32_t width, height, outWidth, outHeight;
    float lumaR, lumaG, lumaB, invWhite;
};
constexpr VkDeviceSize kBytes = VkDeviceSize(MotionLuma::kWidth) * MotionLuma::kMaxHeight;
}  // namespace

void MotionLuma::initialize(VkPhysicalDevice physicalDevice, VkDevice device) noexcept {
    reset();
    physicalDevice_ = physicalDevice;
    device_ = device;
}

void MotionLuma::reset() noexcept {
    if (device_ != VK_NULL_HANDLE) {
        for (auto& slot : slots_) {
            if (slot.mapped) vkUnmapMemory(device_, slot.memory);
            if (slot.buffer != VK_NULL_HANDLE) vkDestroyBuffer(device_, slot.buffer, nullptr);
            if (slot.memory != VK_NULL_HANDLE) vkFreeMemory(device_, slot.memory, nullptr);
        }
        if (pool_ != VK_NULL_HANDLE) vkDestroyDescriptorPool(device_, pool_, nullptr);
        if (pipeline_ != VK_NULL_HANDLE) vkDestroyPipeline(device_, pipeline_, nullptr);
        if (layout_ != VK_NULL_HANDLE) vkDestroyPipelineLayout(device_, layout_, nullptr);
        if (setLayout_ != VK_NULL_HANDLE) vkDestroyDescriptorSetLayout(device_, setLayout_, nullptr);
    }
    slots_ = {};
    pool_ = VK_NULL_HANDLE;
    pipeline_ = VK_NULL_HANDLE;
    layout_ = VK_NULL_HANDLE;
    setLayout_ = VK_NULL_HANDLE;
    device_ = VK_NULL_HANDLE;
    physicalDevice_ = VK_NULL_HANDLE;
    failed_ = false;
}

bool MotionLuma::build() {
    const auto ok = [](VkResult r) { return r == VK_SUCCESS; };
    std::array<VkDescriptorSetLayoutBinding, 2> bindings{};
    bindings[0].binding = 0;
    bindings[0].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
    bindings[1].binding = 1;
    bindings[1].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
    for (auto& b : bindings) {
        b.descriptorCount = 1;
        b.stageFlags = VK_SHADER_STAGE_COMPUTE_BIT;
    }
    VkDescriptorSetLayoutCreateInfo setInfo{};
    setInfo.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO;
    setInfo.bindingCount = std::uint32_t(bindings.size());
    setInfo.pBindings = bindings.data();
    if (!ok(vkCreateDescriptorSetLayout(device_, &setInfo, nullptr, &setLayout_))) return false;
    const VkPushConstantRange push{VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(Push)};
    VkPipelineLayoutCreateInfo layoutInfo{};
    layoutInfo.sType = VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO;
    layoutInfo.setLayoutCount = 1;
    layoutInfo.pSetLayouts = &setLayout_;
    layoutInfo.pushConstantRangeCount = 1;
    layoutInfo.pPushConstantRanges = &push;
    if (!ok(vkCreatePipelineLayout(device_, &layoutInfo, nullptr, &layout_))) return false;
    VkShaderModuleCreateInfo moduleInfo{};
    moduleInfo.sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO;
    moduleInfo.codeSize = motion_luma_spv_size;
    moduleInfo.pCode = reinterpret_cast<const std::uint32_t*>(motion_luma_spv);
    VkShaderModule module = VK_NULL_HANDLE;
    if (!ok(vkCreateShaderModule(device_, &moduleInfo, nullptr, &module))) return false;
    VkComputePipelineCreateInfo pipelineInfo{};
    pipelineInfo.sType = VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO;
    pipelineInfo.stage.sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO;
    pipelineInfo.stage.stage = VK_SHADER_STAGE_COMPUTE_BIT;
    pipelineInfo.stage.module = module;
    pipelineInfo.stage.pName = "main";
    pipelineInfo.layout = layout_;
    const VkResult made = vkCreateComputePipelines(device_, VK_NULL_HANDLE, 1, &pipelineInfo, nullptr, &pipeline_);
    vkDestroyShaderModule(device_, module, nullptr);
    if (!ok(made)) return false;

    const auto count = std::uint32_t(slots_.size());
    const std::array<VkDescriptorPoolSize, 2> sizes{{{VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, count},
                                                     {VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, count}}};
    VkDescriptorPoolCreateInfo poolInfo{};
    poolInfo.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO;
    poolInfo.maxSets = count;
    poolInfo.poolSizeCount = std::uint32_t(sizes.size());
    poolInfo.pPoolSizes = sizes.data();
    if (!ok(vkCreateDescriptorPool(device_, &poolInfo, nullptr, &pool_))) return false;
    VkPhysicalDeviceMemoryProperties memory{};
    vkGetPhysicalDeviceMemoryProperties(physicalDevice_, &memory);
    for (auto& slot : slots_) {
        VkBufferCreateInfo bufferInfo{};
        bufferInfo.sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO;
        bufferInfo.size = kBytes;
        bufferInfo.usage = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;
        bufferInfo.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
        if (!ok(vkCreateBuffer(device_, &bufferInfo, nullptr, &slot.buffer))) return false;
        VkMemoryRequirements need{};
        vkGetBufferMemoryRequirements(device_, slot.buffer, &need);
        const auto type = vulkan::selectReadbackMemoryType(memory, need.memoryTypeBits);
        coherent_ = type.coherent;
        VkMemoryAllocateInfo allocate{};
        allocate.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;
        allocate.allocationSize = need.size;
        allocate.memoryTypeIndex = type.index;
        if (!ok(vkAllocateMemory(device_, &allocate, nullptr, &slot.memory)) ||
            !ok(vkBindBufferMemory(device_, slot.buffer, slot.memory, 0)) ||
            !ok(vkMapMemory(device_, slot.memory, 0, VK_WHOLE_SIZE, 0, &slot.mapped)))
            return false;
        VkDescriptorSetAllocateInfo setAllocate{};
        setAllocate.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO;
        setAllocate.descriptorPool = pool_;
        setAllocate.descriptorSetCount = 1;
        setAllocate.pSetLayouts = &setLayout_;
        if (!ok(vkAllocateDescriptorSets(device_, &setAllocate, &slot.set))) return false;
        const VkDescriptorBufferInfo bufferDesc{slot.buffer, 0, kBytes};
        VkWriteDescriptorSet write{};
        write.sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
        write.dstSet = slot.set;
        write.dstBinding = 1;
        write.descriptorCount = 1;
        write.descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
        write.pBufferInfo = &bufferDesc;
        vkUpdateDescriptorSets(device_, 1, &write, 0, nullptr);
    }
    return true;
}

void MotionLuma::record(VkCommandBuffer command, std::uint32_t frameSlot, VkImageView linearView, std::uint32_t width,
                        std::uint32_t height, const std::array<float, 3>& lumaWeights, float whiteLuma) noexcept {
    if (failed_ || device_ == VK_NULL_HANDLE || frameSlot >= slots_.size() || linearView == VK_NULL_HANDLE ||
        width < kWidth || height == 0 || !(whiteLuma > 0.0f))
        return;
    if (pipeline_ == VK_NULL_HANDLE) {
        try {
            failed_ = !build();
        } catch (...) {
            failed_ = true;
        }
        if (failed_) return;
    }
    Slot& slot = slots_[frameSlot];
    slot.recorded = false;
    // The slot's last frame is done (its results were read before it is used again), so its set may change.
    const VkDescriptorImageInfo image{VK_NULL_HANDLE, linearView, VK_IMAGE_LAYOUT_GENERAL};
    VkWriteDescriptorSet write{};
    write.sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
    write.dstSet = slot.set;
    write.dstBinding = 0;
    write.descriptorCount = 1;
    write.descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
    write.pImageInfo = &image;
    vkUpdateDescriptorSets(device_, 1, &write, 0, nullptr);
    slot.height = std::clamp<std::uint32_t>(std::uint32_t(std::uint64_t(kWidth) * height / width), 1u, kMaxHeight);
    const Push push{width, height, kWidth, slot.height, lumaWeights[0], lumaWeights[1], lumaWeights[2], 1.0f / whiteLuma};
    vkCmdBindPipeline(command, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline_);
    vkCmdBindDescriptorSets(command, VK_PIPELINE_BIND_POINT_COMPUTE, layout_, 0, 1, &slot.set, 0, nullptr);
    vkCmdPushConstants(command, layout_, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(push), &push);
    vkCmdDispatch(command, (kWidth / 4u + 15u) / 16u, (slot.height + 7u) / 8u, 1);
    VkBufferMemoryBarrier host{};
    host.sType = VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER;
    host.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
    host.dstAccessMask = VK_ACCESS_HOST_READ_BIT;
    host.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    host.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    host.buffer = slot.buffer;
    host.size = kBytes;
    vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_HOST_BIT, 0, 0, nullptr, 1,
                         &host, 0, nullptr);
    slot.recorded = true;
}

void MotionLuma::discard(std::uint32_t frameSlot) noexcept {
    if (frameSlot < slots_.size()) slots_[frameSlot].recorded = false;
}

bool MotionLuma::consume(std::uint32_t frameSlot, MotionPicture& out) {
    if (frameSlot >= slots_.size() || !slots_[frameSlot].recorded) return false;
    Slot& slot = slots_[frameSlot];
    slot.recorded = false;
    if (!coherent_) {
        VkMappedMemoryRange range{};
        range.sType = VK_STRUCTURE_TYPE_MAPPED_MEMORY_RANGE;
        range.memory = slot.memory;
        range.size = VK_WHOLE_SIZE;
        vkInvalidateMappedMemoryRanges(device_, 1, &range);
    }
    out.width = int(kWidth);
    out.height = int(slot.height);
    out.luma.resize(std::size_t(kWidth) * slot.height);
    std::memcpy(out.luma.data(), slot.mapped, out.luma.size());
    return true;
}

}  // namespace rawrcam::monitoring
