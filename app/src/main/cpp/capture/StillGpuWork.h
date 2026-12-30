#pragma once
#include <atomic>
#include <cstdint>
#include <utility>

namespace rawrcam::capture {
// Photos taken whose graphics work isn't done yet: merge, demosaic, render. What is left after that (JPEG and DNG
// encoding, saving) runs on the CPU and costs the viewfinder and a recording no frames. The screen switches to Video
// once every photo is past it. Monotonic, process-wide counts, as FullSizeFallbacks; a photo recovered from an earlier
// run isn't counted.
class StillGpuWork {
   public:
    struct Counts {
        std::uint64_t opened = 0, done = 0;
    };
    // done is read first: opened can then never be behind it.
    static Counts counts() noexcept {
        const auto done = done_.load(std::memory_order_acquire);
        return {opened_.load(std::memory_order_acquire), done};
    }

    // One photo's share: opened when the photo is accepted, done at finish() or with the job that holds it, whichever is
    // first, so a photo that fails or is cancelled can't keep the count open.
    class Ticket {
       public:
        Ticket() = default;
        Ticket(const Ticket&) = delete;
        Ticket& operator=(const Ticket&) = delete;
        Ticket(Ticket&& other) noexcept : open_(std::exchange(other.open_, false)) {}
        Ticket& operator=(Ticket&& other) noexcept {
            if (this != &other) {
                finish();
                open_ = std::exchange(other.open_, false);
            }
            return *this;
        }
        ~Ticket() { finish(); }
        static Ticket open() noexcept {
            Ticket ticket;
            ticket.open_ = true;
            opened_.fetch_add(1, std::memory_order_acq_rel);
            return ticket;
        }
        // True the first time.
        bool finish() noexcept {
            if (!std::exchange(open_, false)) return false;
            done_.fetch_add(1, std::memory_order_acq_rel);
            return true;
        }

       private:
        bool open_ = false;
    };

   private:
    static inline std::atomic<std::uint64_t> opened_{0}, done_{0};
};
}  // namespace rawrcam::capture
