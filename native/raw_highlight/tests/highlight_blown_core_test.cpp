// A coloured light bright enough to blow all three channels in its middle. The fully blown pixels may not come out darker
// than the ones beside them that kept a channel (pale blue patches inside white buttons, photo of Dec 29 19:41), a light
// must not turn pink, and a white lamp stays at the level it had.
// Also areas with red left, or red and blue: a sea among warm stone must not turn purple (photo of Dec 30 11:44), and what
// the guide already has right must stay exactly so.
#include <algorithm>
#include <array>
#include <cmath>
#include <cstring>
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <vector>

#include "vk_test_common.hpp"
#include "vulkan_test_context.hpp"

using image_scopes::tests::VulkanTestContext;
using vktest::ck;
using Rgb = std::array<float, 3>;

namespace {
constexpr unsigned N = 192;
constexpr Rgb kCeilings{1.97f, 1.f, 2.41f};  // the photo's white balance
constexpr float kNeutral = 2.41f;

std::vector<uint8_t> halfPixels(const std::vector<float>& values) {
    std::vector<uint8_t> out(values.size() * 2);
    for (size_t i = 0; i < values.size(); ++i) {
        const _Float16 h = static_cast<_Float16>(values[i]);
        std::memcpy(out.data() + i * 2, &h, 2);
    }
    return out;
}

std::vector<float> apply(VulkanTestContext& vk, const std::string& directory, bool preview,
                         const std::vector<float>& pixels, const std::vector<uint16_t>& mask, const Rgb& color) {
    const unsigned scale = preview ? 1 : 2, cells = N / (4 * scale);
    auto input = vk.createRgbaImage(N, N, VK_FORMAT_R16G16B16A16_SFLOAT);
    auto output = vk.createRgbaImage(N, N, VK_FORMAT_R16G16B16A16_SFLOAT);
    auto guide = vk.createRgbaImage(cells, cells, VK_FORMAT_R16G16B16A16_SFLOAT);
    auto clip = vk.createRgbaImage(N / scale, N / scale, VK_FORMAT_R16_UINT);
    std::vector<float> guides(cells * cells * 4, 1.f);
    const float sum = color[0] + color[1] + color[2];
    for (size_t i = 0; i < guides.size(); ++i)
        if (i % 4 < 3) guides[i] = color[i % 4] / sum;
    vk.uploadRgba(input, halfPixels(pixels));
    vk.uploadRgba(output, halfPixels(std::vector<float>(pixels.size())));
    vk.uploadRgba(guide, halfPixels(guides));
    vk.uploadRgba(clip, std::span<const uint8_t>(reinterpret_cast<const uint8_t*>(mask.data()), mask.size() * 2));

    std::ifstream file(directory + (preview ? "/highlight_apply_inplace.spv" : "/highlight_recover.spv"),
                       std::ios::binary | std::ios::ate);
    if (!file) throw std::runtime_error("missing shader");
    std::vector<uint32_t> code(size_t(file.tellg()) / 4);
    file.seekg(0);
    file.read(reinterpret_cast<char*>(code.data()), std::streamsize(code.size() * 4));
    VkShaderModuleCreateInfo sm{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
    sm.codeSize = code.size() * 4;
    sm.pCode = code.data();
    VkShaderModule module;
    ck(vkCreateShaderModule(vk.device(), &sm, nullptr, &module), "shader");
    const std::vector<VkImageView> views = preview ? std::vector{input.view, clip.view, guide.view}
                                                   : std::vector{input.view, output.view, clip.view, guide.view};
    const auto count = uint32_t(views.size());
    std::vector<VkDescriptorSetLayoutBinding> bindings(count);
    for (uint32_t i = 0; i < count; ++i)
        bindings[i] = {i, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr};
    VkDescriptorSetLayoutCreateInfo si{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
    si.bindingCount = count;
    si.pBindings = bindings.data();
    VkDescriptorSetLayout layout;
    ck(vkCreateDescriptorSetLayout(vk.device(), &si, nullptr, &layout), "set layout");
    struct Push {
        unsigned w, h, enabled, pad;
        float ceilings[4];
    } push{N, N, 1, 0, {kCeilings[0], kCeilings[1], kCeilings[2], 0}};
    VkPushConstantRange range{VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(push)};
    VkPipelineLayoutCreateInfo li{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
    li.setLayoutCount = 1;
    li.pSetLayouts = &layout;
    li.pushConstantRangeCount = 1;
    li.pPushConstantRanges = &range;
    VkPipelineLayout pipelineLayout;
    ck(vkCreatePipelineLayout(vk.device(), &li, nullptr, &pipelineLayout), "pipeline layout");
    VkComputePipelineCreateInfo ci{VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO};
    ci.stage.sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO;
    ci.stage.stage = VK_SHADER_STAGE_COMPUTE_BIT;
    ci.stage.module = module;
    ci.stage.pName = "main";
    ci.layout = pipelineLayout;
    VkPipeline pipeline;
    ck(vkCreateComputePipelines(vk.device(), VK_NULL_HANDLE, 1, &ci, nullptr, &pipeline), "pipeline");
    VkDescriptorPoolSize size{VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, count};
    VkDescriptorPoolCreateInfo pi{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};
    pi.maxSets = 1;
    pi.poolSizeCount = 1;
    pi.pPoolSizes = &size;
    VkDescriptorPool pool;
    ck(vkCreateDescriptorPool(vk.device(), &pi, nullptr, &pool), "pool");
    VkDescriptorSetAllocateInfo ai{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};
    ai.descriptorPool = pool;
    ai.descriptorSetCount = 1;
    ai.pSetLayouts = &layout;
    VkDescriptorSet set;
    ck(vkAllocateDescriptorSets(vk.device(), &ai, &set), "set");
    std::vector<VkDescriptorImageInfo> infos(count);
    std::vector<VkWriteDescriptorSet> writes(count);
    for (uint32_t i = 0; i < count; ++i) {
        infos[i] = {VK_NULL_HANDLE, views[i], VK_IMAGE_LAYOUT_GENERAL};
        writes[i] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, nullptr,   set,     i,      0, 1,
                     VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,       &infos[i], nullptr, nullptr};
    }
    vkUpdateDescriptorSets(vk.device(), count, writes.data(), 0, nullptr);
    vk.beginCommands();
    vkCmdBindPipeline(vk.commandBuffer(), VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
    vkCmdBindDescriptorSets(vk.commandBuffer(), VK_PIPELINE_BIND_POINT_COMPUTE, pipelineLayout, 0, 1, &set, 0, nullptr);
    vkCmdPushConstants(vk.commandBuffer(), pipelineLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(push), &push);
    vkCmdDispatch(vk.commandBuffer(), N / 16, N / 16, 1);
    vk.submitAndWait();
    const auto bytes = vk.downloadRgba(preview ? input : output);
    std::vector<float> result(pixels.size());
    for (size_t i = 0; i < result.size(); ++i) {
        uint16_t h;
        std::memcpy(&h, bytes.data() + 2 * i, 2);
        result[i] = vktest::halfToFloat(h);
    }
    vkDestroyDescriptorPool(vk.device(), pool, nullptr);
    vkDestroyPipeline(vk.device(), pipeline, nullptr);
    vkDestroyPipelineLayout(vk.device(), pipelineLayout, nullptr);
    vkDestroyDescriptorSetLayout(vk.device(), layout, nullptr);
    vkDestroyShaderModule(vk.device(), module, nullptr);
    vk.destroyRgbaImage(input);
    vk.destroyRgbaImage(output);
    vk.destroyRgbaImage(guide);
    vk.destroyRgbaImage(clip);
    return result;
}

bool light(VulkanTestContext& vk, const std::string& directory, bool preview, const char* name, const Rgb& color) {
    // A round light, brightest in the middle: 1.6 times what its last channel needs to clip.
    const unsigned scale = preview ? 1 : 2, M = N / scale;
    float needed = 0;
    for (int k = 0; k < 3; ++k) needed = std::max(needed, kCeilings[k] / color[k]);
    std::vector<float> pixels(N * N * 4, 1.f);
    std::vector<uint16_t> mask(M * M);
    for (unsigned y = 0; y < N; ++y)
        for (unsigned x = 0; x < N; ++x) {
            // One level for each mask texel, as the sensor's own cells have.
            const float dx = float(x / scale) - M / 2.f, dy = float(y / scale) - M / 2.f;
            const float level = needed * 1.6f * std::exp(-(dx * dx + dy * dy) / (2 * 30.f * 30.f));
            for (unsigned k = 0; k < 3; ++k) {
                const float v = color[k] * level;
                pixels[(y * N + x) * 4 + k] = std::min(v, kCeilings[k]);
                if (v >= kCeilings[k]) mask[(y / scale) * M + x / scale] |= uint16_t(k == 0 ? 1 : k == 1 ? 6 : 8);
            }
        }
    const auto out = apply(vk, directory, preview, pixels, mask, color);
    const auto blown = [&](unsigned x, unsigned y) { return mask[(y / scale) * M + x / scale] == 15; };
    // How far a fully blown pixel falls under its channels' clip levels, the neighbour's green against its own, and the
    // least green of a blown pixel against its red and blue (pink).
    float floor = 1e9f, step = 1e9f, pink = 1e9f, middle = 0;
    for (unsigned y = 1; y < N - 1; ++y)
        for (unsigned x = 1; x < N - 1; ++x) {
            if (!blown(x, y)) continue;
            const float* p = &out[(y * N + x) * 4];
            for (int k = 0; k < 3; ++k) floor = std::min(floor, p[k] / kCeilings[k]);
            pink = std::min(pink, p[1] / std::min(p[0], p[2]));
            for (const auto [nx, ny] : {std::array{x - 1, y}, std::array{x + 1, y}, std::array{x, y - 1}, std::array{x, y + 1}})
                if (!blown(nx, ny)) step = std::min(step, p[1] / out[(ny * N + nx) * 4 + 1]);
            if (x == N / 2 && y == N / 2) middle = p[1];
        }
    const bool white = color[0] == color[1] && color[1] == color[2];
    const bool good = floor > .98f && step > .24f && pink > .95f * std::min(1.f, color[1] / std::min(color[0], color[2])) &&
                      (!white || std::abs(middle - kNeutral) < .01f);
    std::cout << (good ? "ok   " : "BAD  ") << (preview ? "viewfinder " : "photo      ") << name << ": lowest channel "
              << floor << " of its clip level, step at the edge " << step << ", green over red/blue " << pink
              << ", middle " << middle << '\n';
    return good;
}
// An even area of [color] (its real, unclipped values) with [guide] as the colour from around it, at two lens shadings.
bool area(VulkanTestContext& vk, const std::string& directory, bool preview, const char* name, const Rgb& color,
          const Rgb& guide, bool guideIsRight) {
    const unsigned scale = preview ? 1 : 2, M = N / scale;
    bool good = true;
    for (const float shading : {1.f, 2.f}) {
        std::vector<float> pixels(N * N * 4, 1.f);
        uint16_t state = 0;
        for (unsigned k = 0; k < 3; ++k)
            if (color[k] >= kCeilings[k]) state |= uint16_t(k == 0 ? 1 : k == 1 ? 6 : 8);
        for (size_t i = 0; i < pixels.size(); ++i)
            if (i % 4 < 3) pixels[i] = std::min(color[i % 4], kCeilings[i % 4]) * shading;
        const auto out = apply(vk, directory, preview, pixels, std::vector<uint16_t>(size_t(M) * M, state), guide);
        const float* p = &out[(size_t(N / 2) * N + N / 2) * 4];
        const Rgb v{p[0] / shading, p[1] / shading, p[2] / shading};
        float error = 0;
        for (int k = 0; k < 3; ++k) error = std::max(error, std::abs(v[k] / color[k] - 1.f));
        const float pink = std::min(v[0], v[2]) / v[1];
        const bool fine = guideIsRight ? error < .005f : pink < 1.f && std::abs(v[0] / color[0] - 1.f) < .005f;
        std::cout << (fine ? "ok   " : "BAD  ") << (preview ? "viewfinder " : "photo      ") << name << " x" << shading << ": "
                  << v[0] << ' ' << v[1] << ' ' << v[2] << ", real " << color[0] << ' ' << color[1] << ' ' << color[2] << '\n';
        good &= fine;
    }
    return good;
}
}  // namespace

int main(int argc, char** argv) {
    try {
        if (argc != 2) throw std::runtime_error("usage: highlight_blown_core_test SPIRV_DIRECTORY");
        VulkanTestContext vk;
        bool good = true;
        for (bool preview : {false, true}) {
            good &= light(vk, argv[1], preview, "blue button", {.24f, .30f, 1.f});
            good &= light(vk, argv[1], preview, "deep blue LED", {.05f, .12f, 1.f});
            good &= light(vk, argv[1], preview, "red lamp", {1.f, .12f, .10f});
            good &= light(vk, argv[1], preview, "green sign", {.2f, 1.f, .35f});
            good &= light(vk, argv[1], preview, "warm lamp", {1.f, .70f, .30f});
            good &= light(vk, argv[1], preview, "white lamp", {1.f, 1.f, 1.f});
            // Green and blue gone, the guide from warm stone: 0.36 / 0.30 / 0.34 on the photo.
            good &= area(vk, argv[1], preview, "sea among stone", {1.40f, 2.00f, 2.60f}, {.36f, .30f, .34f}, false);
            good &= area(vk, argv[1], preview, "darker sea among stone", {1.05f, 1.60f, 2.45f}, {.36f, .30f, .34f}, false);
            // The guide has their own colour: not touched.
            good &= area(vk, argv[1], preview, "sea beside unblown sea", {1.40f, 2.00f, 2.60f}, {1.40f, 2.00f, 2.60f}, true);
            good &= area(vk, argv[1], preview, "deep blue lamp", {.45f, 1.05f, 6.f}, {.45f, 1.05f, 6.f}, true);
            good &= area(vk, argv[1], preview, "violet lamp", {1.90f, 1.05f, 4.2f}, {1.90f, 1.05f, 4.2f}, true);
            good &= area(vk, argv[1], preview, "orange wall", {1.80f, 1.10f, .40f}, {1.80f, 1.10f, .40f}, true);
            good &= area(vk, argv[1], preview, "purple flower", {1.80f, 1.02f, 2.10f}, {1.80f, 1.02f, 2.10f}, true);
        }
        return good ? 0 : 1;
    } catch (const std::exception& e) {
        std::cerr << e.what() << '\n';
        return 1;
    }
}
