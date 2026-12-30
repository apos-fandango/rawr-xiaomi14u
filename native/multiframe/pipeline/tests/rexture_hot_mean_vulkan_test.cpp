// The search for warm pixels on a burst's mean (rx_hot_mean.comp), its three modes as prepareDefectList runs them, on a
// synthetic BGGR burst in daylight (white balance 2.26 / 1 / 1.89: red and blue read about half of green):
//  - left half: thin bright neutral lines at every angle over a dark ground (ropes, window frames, edges);
//  - right half: a grid of one-colour defects, each a small cross over the same-colour sites around it, red, green and blue.
// Expected: every defect is listed, and on the lines (sharper than a lens draws them) less than a tenth of the sites that
// comparing before white balance lists there (gains of 1, as until Dec 30): all green ones, magenta dashes in the photo.
#include <rawr/raw_gpu_pipeline/VulkanExecutor.h>
#include <rawr/raw_merge_common/RawMergeCommon.h>

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <stdexcept>
#include <utility>
#include <vector>

#include "vk_test_common.hpp"
namespace {
struct Gpu {
    vktest::Ctx c = vktest::ctx();
    VkCommandPool pool{};
    VkCommandBuffer cmd{};
    VkFence fence{};
    Gpu() {
        VkCommandPoolCreateInfo pi{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
        pi.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
        pi.queueFamilyIndex = c.qf;
        vktest::ck(vkCreateCommandPool(c.dev, &pi, nullptr, &pool), "pool");
        VkCommandBufferAllocateInfo ai{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
        ai.commandPool = pool;
        ai.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
        ai.commandBufferCount = 1;
        vktest::ck(vkAllocateCommandBuffers(c.dev, &ai, &cmd), "cmd");
        VkFenceCreateInfo fi{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
        vktest::ck(vkCreateFence(c.dev, &fi, nullptr, &fence), "fence");
    }
    ~Gpu() {
        vkDeviceWaitIdle(c.dev);
        vkDestroyFence(c.dev, fence, nullptr);
        vkDestroyCommandPool(c.dev, pool, nullptr);
        vktest::delCtx(c);
    }
    template <typename F>
    void oneShot(F&& record) {
        vktest::ck(vkResetCommandBuffer(cmd, 0), "reset");
        VkCommandBufferBeginInfo bi{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
        bi.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
        vktest::ck(vkBeginCommandBuffer(cmd, &bi), "begin");
        record(cmd);
        vktest::ck(vkEndCommandBuffer(cmd), "end");
        VkSubmitInfo si{VK_STRUCTURE_TYPE_SUBMIT_INFO};
        si.commandBufferCount = 1;
        si.pCommandBuffers = &cmd;
        vktest::ck(vkResetFences(c.dev, 1, &fence), "reset fence");
        vktest::ck(vkQueueSubmit(c.q, 1, &si, fence), "submit");
        vktest::ck(vkWaitForFences(c.dev, 1, &fence, VK_TRUE, UINT64_MAX), "wait");
    }
};

void barrier(VkCommandBuffer cmd, VkImage image, VkImageLayout from, VkImageLayout to) {
    VkImageMemoryBarrier b{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};
    b.srcAccessMask = VK_ACCESS_MEMORY_WRITE_BIT;
    b.dstAccessMask = VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT;
    b.oldLayout = from;
    b.newLayout = to;
    b.srcQueueFamilyIndex = b.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    b.image = image;
    b.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, 0, nullptr, 0,
                         nullptr, 1, &b);
}

constexpr int W = 512, H = 256, kFrames = 3, kMax = 1 << 16;
constexpr float kBlack = 64.0f, kWhite = 1023.0f;
constexpr std::array<float, 3> kWb{{2.26f, 1.0f, 1.89f}};
struct Pc {
    float black[4];
    float white;
    int32_t width, height, mode, frame, frames, shift, maxCount;
    float alpha, beta, pad[2];
    float gain[4];
};
static_assert(sizeof(Pc) == 80);
int channel(int x, int y) { return ((x + y) & 1) != 0 ? 1 : ((y & 1) == 0 ? 2 : 0); }  // BGGR
}  // namespace

int main() {
    try {
        using namespace rawr::raw_gpu_pipeline;
        constexpr float kPi = 3.14159265f;
        std::vector<float> v(size_t(W) * H, 0.0f);
        // 16 lines, 1.2 px wide, through their own 64 x 64 px cells; 4 x 4 samples a pixel.
        for (int y = 0; y < H; ++y)
            for (int x = 0; x < W; ++x) {
                float level = 0.02f;
                if (x < W / 2) {
                    const int cell = (y / 64) * 4 + x / 64;
                    const float a = kPi * (float(cell) + 0.37f) / 16.0f;
                    float covered = 0.0f;
                    for (int s = 0; s < 16; ++s) {
                        const float dx = float(x % 64) + (float(s % 4) + 0.5f) / 4.0f - 32.0f;
                        const float dy = float(y % 64) + (float(s / 4) + 0.5f) / 4.0f - 32.0f;
                        if (std::fabs(-dx * std::sin(a) + dy * std::cos(a)) < 0.6f && std::hypot(dx, dy) < 24.0f) covered += 1.0f / 16.0f;
                    }
                    level += 0.5f * covered;
                }
                v[size_t(y) * W + size_t(x)] = level / kWb[size_t(channel(x, y))];
            }
        std::vector<std::pair<int, int>> defects;
        for (int k = 0; k < 24; ++k) {
            const int x = W / 2 + 20 + (k % 6) * 40 + (k & 1), y = 24 + (k / 6) * 56 + ((k / 2) & 1);
            defects.emplace_back(x, y);
            const auto add = [&](int dx, int dy, float e) { v[size_t(y + dy) * W + size_t(x + dx)] += e; };
            add(0, 0, 0.08f);
            add(-2, 0, 0.04f), add(2, 0, 0.04f), add(0, 2, 0.03f);
        }
        std::vector<uint16_t> raw(v.size());
        for (size_t i = 0; i < v.size(); ++i) raw[i] = uint16_t(std::lround(kBlack + std::min(v[i], 1.0f) * (kWhite - kBlack)));

        Gpu gpu;
        auto& c = gpu.c;
        auto image = vktest::mkImg(c.pd, c.dev, W, H, VK_FORMAT_R16_UINT, VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT);
        const auto host = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
        const VkDeviceSize rawBytes = VkDeviceSize(raw.size()) * 2, planeBytes = VkDeviceSize(W / 2) * H * 4, listBytes = 16 + VkDeviceSize(kMax) * 8;
        auto up = vktest::mkBuf(c.pd, c.dev, rawBytes, VK_BUFFER_USAGE_TRANSFER_SRC_BIT, host);
        auto sum = vktest::mkBuf(c.pd, c.dev, planeBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, host);
        auto excess = vktest::mkBuf(c.pd, c.dev, planeBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, host);
        auto list = vktest::mkBuf(c.pd, c.dev, listBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, host);
        void* mapped = nullptr;
        vktest::ck(vkMapMemory(c.dev, up.m, 0, VK_WHOLE_SIZE, 0, &mapped), "map up");
        std::memcpy(mapped, raw.data(), size_t(rawBytes));
        vkUnmapMemory(c.dev, up.m);
        VulkanExecutor exec;
        exec.initialize(c.dev, false);
        gpu.oneShot([&](VkCommandBuffer cmd) {
            barrier(cmd, image.i, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            VkBufferImageCopy cp{};
            cp.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
            cp.imageExtent = {uint32_t(W), uint32_t(H), 1};
            vkCmdCopyBufferToImage(cmd, up.b, image.i, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &cp);
            barrier(cmd, image.i, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL);
        });
        const auto search = [&](const std::array<float, 4>& gains) {
            void* p = nullptr;
            vktest::ck(vkMapMemory(c.dev, list.m, 0, VK_WHOLE_SIZE, 0, &p), "map list");
            std::memset(p, 0, 16);
            exec.beginBatch();
            gpu.oneShot([&](VkCommandBuffer cmd) {
                Pc pc{};
                for (int i = 0; i < 4; ++i) pc.black[i] = kBlack, pc.gain[i] = gains[size_t(i)];
                pc.white = kWhite;
                pc.width = W, pc.height = H, pc.frames = kFrames, pc.maxCount = kMax;
                pc.alpha = 2e-4f, pc.beta = 2e-6f;
                const DispatchBindings bindings{{ImageBinding{0u, image.v, VK_IMAGE_LAYOUT_GENERAL}},
                                                {BufferBinding{1u, sum.b}, BufferBinding{2u, list.b}, BufferBinding{3u, excess.b}}};
                const auto run = [&](int mode, int frame) {
                    pc.mode = mode, pc.frame = frame;
                    exec.record(cmd, ShaderId::RxHotMean, bindings, &pc, sizeof(pc), uint32_t(mode == 2 ? W + 15 : W / 2 + 15) / 16u, uint32_t(H + 15) / 16u);
                    VkMemoryBarrier b{VK_STRUCTURE_TYPE_MEMORY_BARRIER};
                    b.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
                    b.dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_HOST_READ_BIT;
                    vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_HOST_BIT, 0, 1, &b, 0, nullptr, 0, nullptr);
                };
                for (int f = 0; f < kFrames; ++f) run(0, f);
                run(1, 0);
                run(2, 0);
            });
            const auto* words = static_cast<const uint32_t*>(p);
            const auto* at = reinterpret_cast<const int32_t*>(words + 4);
            std::vector<std::pair<int, int>> sites;
            for (uint32_t i = 0; i < std::min(words[0], uint32_t(kMax)); ++i) sites.emplace_back(at[2 * i], at[2 * i + 1]);
            vkUnmapMemory(c.dev, list.m);
            return sites;
        };
        const auto report = [&](const char* name, const std::vector<std::pair<int, int>>& sites) {
            int lineSites = 0, lineGreen = 0, found = 0;
            for (const auto& [x, y] : sites)
                if (x < W / 2) ++lineSites, lineGreen += channel(x, y) == 1;
            for (const auto& d : defects) found += std::find(sites.begin(), sites.end(), d) != sites.end();
            std::printf("%s: %d sites on the lines (%d green), %d of %zu defects\n", name, lineSites, lineGreen, found, defects.size());
            return std::pair{lineSites, found};
        };
        const auto raws = report("before white balance", search({1.0f, 1.0f, 1.0f, 1.0f}));
        const auto balanced = report("after white balance", search(rawr::raw_merge_common::gainByPhase(rawr::raw_merge_common::CfaPattern::BGGR, kWb)));
        exec.reset();
        for (auto* b : {&up, &sum, &excess, &list}) vktest::delBuf(c.dev, *b);
        vktest::delImg(c.dev, image);
        if (raws.first < 100) throw std::runtime_error("the lines no longer provoke the old rule: the scene proves nothing");
        if (balanced.first * 10 > raws.first) throw std::runtime_error("thin bright lines are taken for warm pixels");
        if (balanced.second != int(defects.size())) throw std::runtime_error("real defects are missed");
        std::puts("rexture_hot_mean_vulkan_test passed");
        return 0;
    } catch (const std::exception& e) {
        std::fprintf(stderr, "FAIL: %s\n", e.what());
        return 1;
    }
}
