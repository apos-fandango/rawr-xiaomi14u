#include <fcntl.h>
#include <unistd.h>

#include <atomic>
#include <cassert>
#include <chrono>
#include <stdexcept>
#include <thread>
#include <iostream>
#include <type_traits>

#include "camera/CameraCallbackLifetime.h"
#include "imaging/FrameIngressQueue.h"
#include "imaging/FrameLimits.h"
#include "imaging/FramePairer.h"
#include "support/JoinGuard.h"
#include "vulkan/DeviceObjects.h"

#include <string>
#include <vector>
#include "support/UniqueFd.h"

struct AImage {
    int id;
};
namespace {
int imagesDeleted = 0;
}
extern "C" void AImage_delete(AImage* image) {
    if (image) {
        ++imagesDeleted;
        delete image;
    }
}
namespace {
std::vector<std::string> destroyed;
}
extern "C" {
VKAPI_ATTR void VKAPI_CALL vkDestroyImage(VkDevice, VkImage h, const VkAllocationCallbacks*) {
    destroyed.push_back("image" + std::to_string(reinterpret_cast<uintptr_t>(h)));
}
VKAPI_ATTR void VKAPI_CALL vkDestroyImageView(VkDevice, VkImageView h, const VkAllocationCallbacks*) {
    destroyed.push_back("view" + std::to_string(reinterpret_cast<uintptr_t>(h)));
}
VKAPI_ATTR void VKAPI_CALL vkDestroyBuffer(VkDevice, VkBuffer h, const VkAllocationCallbacks*) {
    destroyed.push_back("buffer" + std::to_string(reinterpret_cast<uintptr_t>(h)));
}
VKAPI_ATTR void VKAPI_CALL vkFreeMemory(VkDevice, VkDeviceMemory h, const VkAllocationCallbacks*) {
    destroyed.push_back("memory" + std::to_string(reinterpret_cast<uintptr_t>(h)));
}
VKAPI_ATTR void VKAPI_CALL vkDestroyPipeline(VkDevice, VkPipeline h, const VkAllocationCallbacks*) {
    destroyed.push_back("pipeline" + std::to_string(reinterpret_cast<uintptr_t>(h)));
}
VKAPI_ATTR void VKAPI_CALL vkDestroyPipelineLayout(VkDevice, VkPipelineLayout h, const VkAllocationCallbacks*) {
    destroyed.push_back("layout" + std::to_string(reinterpret_cast<uintptr_t>(h)));
}
VKAPI_ATTR void VKAPI_CALL vkDestroyDescriptorSetLayout(VkDevice, VkDescriptorSetLayout h,
                                                        const VkAllocationCallbacks*) {
    destroyed.push_back("setLayout" + std::to_string(reinterpret_cast<uintptr_t>(h)));
}
VKAPI_ATTR void VKAPI_CALL vkDestroyDescriptorPool(VkDevice, VkDescriptorPool h, const VkAllocationCallbacks*) {
    destroyed.push_back("pool" + std::to_string(reinterpret_cast<uintptr_t>(h)));
}
VKAPI_ATTR void VKAPI_CALL vkDestroyShaderModule(VkDevice, VkShaderModule h, const VkAllocationCallbacks*) {
    destroyed.push_back("module" + std::to_string(reinterpret_cast<uintptr_t>(h)));
}
VKAPI_ATTR void VKAPI_CALL vkDestroySampler(VkDevice, VkSampler h, const VkAllocationCallbacks*) {
    destroyed.push_back("sampler" + std::to_string(reinterpret_cast<uintptr_t>(h)));
}
}
template <typename Handle>
Handle fakeHandle(uintptr_t id) {
    return reinterpret_cast<Handle>(id);
}
using namespace rawrcam;

int newFd() {
    int descriptors[2];
    assert(pipe(descriptors) == 0);
    close(descriptors[1]);
    return descriptors[0];
}
bool closed(int fd) { return fcntl(fd, F_GETFD) == -1; }
imaging::AcquiredRawFrame frame(int id, int fd, uint64_t timestamp, uint64_t generation) {
    return {new AImage{id}, nullptr, fd, timestamp, generation};
}
int main() {
    static_assert(!std::is_copy_constructible_v<support::UniqueFd>);
    static_assert(!std::is_copy_constructible_v<imaging::RawFrameLease>);
    static_assert(std::is_nothrow_move_constructible_v<imaging::RawFrameLease>);
    int fd = newFd();
    {
        support::UniqueFd owner(fd);
        support::UniqueFd moved(std::move(owner));
        assert(owner.get() == -1 && moved.get() == fd);
        int replacement = newFd();
        moved.reset(replacement);
        assert(closed(fd));
        fd = moved.release();
        assert(!closed(fd));
    }
    close(fd);
    int leaseFd = newFd();
    {
        imaging::RawFrameLease lease(frame(1, leaseFd, 100, 10));
        imaging::RawFrameLease moved(std::move(lease));
        assert(lease.get().image == nullptr && moved.get().acquireFenceFd == leaseFd);
        auto transferred = moved.release();
        assert(!closed(leaseFd) && imagesDeleted == 0);
        AImage_delete(transferred.image);
        close(transferred.acquireFenceFd);
    }
    assert(imagesDeleted == 1 && closed(leaseFd));
    // Backlog is bounded before the consumer starts; rejected/evicted leases close exactly once.
    unsigned consumedImages = 0, consumedMetadata = 0;
    imaging::FrameIngressQueue::Drops observed{};
    imaging::FrameIngressQueue queue(
        [&](imaging::FrameIngressQueue::Event event, imaging::FrameIngressQueue::Drops drops) {
            observed.images += drops.images;
            observed.metadata += drops.metadata;
            if (std::holds_alternative<imaging::RawFrameLease>(event.payload)) ++consumedImages;
            if (std::holds_alternative<metadata::FrameMetadataSnapshot>(event.payload)) ++consumedMetadata;
        });
    // The queue holds imaging::ingressImages() waiting images (X14U: 3; upstream 1); one more evicts the oldest.
    const int depth = int(imaging::ingressImages());
    std::vector<int> held;
    for (int i = 0; i <= depth; ++i) {
        held.push_back(newFd());
        queue.enqueue(frame(2 + i, held.back(), uint64_t(100 * (i + 1)), 10));
    }
    assert(closed(held[0]) && imagesDeleted == 2);
    int stale = newFd();
    queue.enqueue(frame(2 + depth + 1, stale, 999, 9));
    assert(closed(held[1]) && queue.latestTimestamp(10) == uint64_t(100 * (depth + 1)) &&
           queue.latestTimestamp(9) == 0);
    for (int i = 0; i < 9; ++i) queue.enqueue(metadata::FrameMetadataSnapshot{});
    queue.start();
    queue.stop();
    assert(consumedImages == unsigned(depth) && consumedMetadata == 8);
    assert(observed.images == 2 && observed.metadata == 1);
    assert(imagesDeleted == 3 + depth && closed(stale));
    // X14U: at rest (Rawr hidden, nothing being saved) the worker hardly ticks, and still takes what arrives at once.
    {
        std::atomic<unsigned> ticks{0}, arrived{0};
        imaging::FrameIngressQueue resting([&](imaging::FrameIngressQueue::Event event, imaging::FrameIngressQueue::Drops) {
            ++(std::holds_alternative<std::monostate>(event.payload) ? ticks : arrived);
        });
        resting.start();
        std::this_thread::sleep_for(std::chrono::milliseconds(300));
        assert(ticks > 5);
        resting.setLowPowerIdle(true);
        std::this_thread::sleep_for(std::chrono::milliseconds(50));
        const unsigned before = ticks;
        std::this_thread::sleep_for(std::chrono::milliseconds(500));
        assert(ticks == before);
        assert(resting.enqueue(metadata::FrameMetadataSnapshot{}));
        std::this_thread::sleep_for(std::chrono::milliseconds(100));
        assert(arrived == 1);
        resting.setLowPowerIdle(false);
        std::this_thread::sleep_for(std::chrono::milliseconds(300));
        assert(ticks > before + 5);
        resting.stop();
    }
    int rejected = newFd();
    queue.enqueue(frame(2 + depth + 2, rejected, 300, 10));
    assert(closed(rejected) && imagesDeleted == 4 + depth);
    assert(!queue.enqueue(metadata::FrameMetadataSnapshot{}));
    // Splitting a lease: the image moves out, the fence stays and closes on replacement.
    int splitFd = newFd();
    {
        imaging::RawFrameLease lease(frame(6, splitFd, 400, 10));
        imaging::RawFrameLease image = lease.takeImage();
        assert(!lease && lease.fence() == splitFd && image && image.fence() == -1);
        int replacement = newFd();
        lease.resetFence(replacement);
        assert(closed(splitFd) && lease.fence() == replacement);
        image.reset();
        assert(imagesDeleted == 6 - 1 + depth);
    }
    // Pairer: replacement, trim, matching, and destruction release each lease once.
    {
        imaging::FramePairer pairer;
        int replaced = newFd(), oldest = newFd(), matchedFd = newFd(), pending = newFd();
        pairer.putImage(500, imaging::RawFrameLease(frame(7, replaced, 500, 10)));
        pairer.putImage(500, imaging::RawFrameLease(frame(8, oldest, 500, 10)));
        assert(closed(replaced) && imagesDeleted == 7 - 1 + depth);
        pairer.putImage(600, imaging::RawFrameLease(frame(9, matchedFd, 600, 10)));
        pairer.putImage(700, imaging::RawFrameLease(frame(10, pending, 700, 10)));
        assert(pairer.trim(2, 3) == 1 && closed(oldest) && imagesDeleted == 8 - 1 + depth);
        pairer.putMetadata(600, {});
        {
            imaging::MatchedFrame matched{};
            assert(pairer.takeMatched(600, &matched) && matched.image.fence() == matchedFd);
            assert(imagesDeleted == 8 - 1 + depth);
        }
        assert(closed(matchedFd) && imagesDeleted == 9 - 1 + depth && !closed(pending));
    }
    assert(imagesDeleted == 10 - 1 + depth);
    // Device objects: reverse creation order; appended and moved objects are destroyed once.
    {
        const auto device = fakeHandle<VkDevice>(99);
        vulkan::DeviceObjects entry(device);
        entry.adoptImage(fakeHandle<VkImage>(1));
        entry.adoptMemory(fakeHandle<VkDeviceMemory>(2));
        entry.adoptView(VK_NULL_HANDLE);
        {
            vulkan::DeviceObjects failed(device);
            failed.adoptImage(fakeHandle<VkImage>(3));
        }
        assert((destroyed == std::vector<std::string>{"image3"}));
        vulkan::DeviceObjects candidate(device);
        candidate.adoptBuffer(fakeHandle<VkBuffer>(4));
        candidate.adoptView(fakeHandle<VkImageView>(5));
        entry.append(std::move(candidate));
        vulkan::DeviceObjects moved(std::move(entry));
        entry.reset();
        assert(destroyed.size() == 1);
    }
    assert((destroyed == std::vector<std::string>{"image3", "view5", "buffer4", "memory2", "image1"}));
    // Every object kind reaches its own destroy call; an OwnedImage releases view, image, then memory.
    destroyed.clear();
    {
        vulkan::DeviceObjects all(fakeHandle<VkDevice>(99));
        all.adoptDescriptorSetLayout(fakeHandle<VkDescriptorSetLayout>(1));
        all.adoptPipelineLayout(fakeHandle<VkPipelineLayout>(2));
        all.adoptPipeline(fakeHandle<VkPipeline>(3));
        all.adoptDescriptorPool(fakeHandle<VkDescriptorPool>(4));
        all.adoptShaderModule(fakeHandle<VkShaderModule>(5));
        all.adoptSampler(fakeHandle<VkSampler>(6));
        rawr::vk::OwnedImage owned{};
        owned.memory = fakeHandle<VkDeviceMemory>(7);
        owned.image = fakeHandle<VkImage>(8);
        owned.view = fakeHandle<VkImageView>(9);
        all.adoptOwnedImage(owned);
    }
    assert((destroyed == std::vector<std::string>{"view9", "image8", "memory7", "sampler6", "module5", "pool4",
                                                  "pipeline3", "layout2", "setLayout1"}));
    // Revocation blocks late callbacks while retaining an already admitted callback.
    struct Owner {
    } owner;
    auto lifetime = std::make_shared<camera::CameraCallbackLifetime<Owner>>();
    lifetime->owner = &owner;
    {
        camera::CameraCallbackGuard<Owner> admitted(lifetime);
        assert(admitted.owner == &owner && lifetime->inFlight == 1);
        {
            std::lock_guard<std::mutex> lock(lifetime->mutex);
            lifetime->owner = nullptr;
        }
        camera::CameraCallbackGuard<Owner> late(lifetime);
        assert(late.owner == nullptr && lifetime->inFlight == 1);
    }
    assert(lifetime->inFlight == 0);
    // A throw after some workers started (a failed later thread start) joins them instead of std::terminate.
    {
        std::atomic<int> finished{0};
        bool caught = false;
        try {
            std::vector<std::thread> threads;
            support::JoinGuard joinAll(threads);
            for (int i = 0; i < 2; ++i)
                threads.emplace_back([&finished] {
                    std::this_thread::sleep_for(std::chrono::milliseconds(20));
                    ++finished;
                });
            throw std::runtime_error("thread start failed");
        } catch (const std::runtime_error&) {
            caught = true;
        }
        assert(caught && finished == 2);
    }
    std::cout << "NATIVE_OWNERSHIP_PASS\n";
}
