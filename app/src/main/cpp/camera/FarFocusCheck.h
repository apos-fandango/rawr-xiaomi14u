#pragma once
// X14U far check (user, Dec 29: "tap to focus on far subjects is not as infinity"). The camera's autofocus stops up to
// 0.18 D off on far subjects on the 1x lens, more on a warm phone. After a tap's or half press's scan that landed far,
// the lens goes once to its infinity, the RAW detail in the focus box is compared, and the sharper of the two places is
// kept (his Focus check sweeps: autofocus alone 65 % of the best detail at worst, the better of the two 89 %).
// Logic only (host test far_focus_check_test); the controller moves the lens, the session measures.
#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <mutex>
#include <optional>
#include <string>
#include <utility>
#include <vector>

namespace rawrcam::camera {

struct FarFocusReading {
    std::uint64_t timestampNs = 0;
    float diopters = 0;  // where the lens says it was
    double detail = 0;
};

class FarFocusCheck {
   public:
    enum class Action { None, GoToInfinity, KeepInfinity, KeepAutofocus, GiveUp };
    // The scan's readings that count as far (on the lens's own scale; infinity is 0.5 D there), and how near infinity
    // needs no check.
    static constexpr float kFarthest = 0.2f, kNearest = 0.85f, kSame = 0.035f;
    static constexpr int kFrames = 2;         // compared at each place
    static constexpr int kSettleFrames = 2;   // left out after the lens says it has arrived
    static constexpr double kSpread = 0.15;   // two frames at one place differ by more: movement, not focus
    static constexpr double kGain = 1.02;     // infinity must be this much better
    static constexpr std::int64_t kTimeoutNs = 900'000'000;

    static bool applies(float autofocus, float infinity) {
        return infinity > 0 && std::isfinite(autofocus) && autofocus >= kFarthest && autofocus <= kNearest &&
               std::fabs(autofocus - infinity) > kSame;
    }

    // [afterNs]: the sensor time of the latest frame known; only later ones count.
    void start(float autofocus, float infinity, std::uint64_t afterNs) {
        *this = {};
        running_ = true;
        autofocus_ = autofocus;
        infinity_ = infinity;
        startNs_ = afterNs;
    }
    void stop() { running_ = false; }
    bool running() const { return running_; }
    bool moved() const { return moved_; }
    float autofocus() const { return autofocus_; }
    float infinity() const { return infinity_; }
    double detailAtAutofocus() const { return mean(here_); }
    double detailAtInfinity() const { return mean(there_); }

    Action onReading(const FarFocusReading& r) {
        if (!running_ || r.timestampNs <= startNs_ || !(r.detail > 0)) return Action::None;
        if (!moved_) {
            if (std::fabs(r.diopters - autofocus_) > 0.03f) return Action::None;
            here_.push_back(r.detail);
            if (int(here_.size()) < kFrames) return Action::None;
            if (unsteady(here_)) return end(Action::GiveUp);
            moved_ = true;
            return Action::GoToInfinity;
        }
        if (std::fabs(r.diopters - infinity_) > 0.045f) return Action::None;
        if (settled_ < kSettleFrames) {
            ++settled_;
            return Action::None;
        }
        there_.push_back(r.detail);
        return int(there_.size()) < kFrames ? Action::None : decide();
    }
    // The time is up, or a photo is being taken: with what is there. Infinity only if it has been seen sharper.
    Action finish() {
        if (!running_) return Action::None;
        if (!moved_) return end(Action::GiveUp);
        return there_.empty() ? end(Action::KeepAutofocus) : decide();
    }
    bool timedOut(std::uint64_t nowNs) const { return running_ && nowNs > startNs_ + std::uint64_t(kTimeoutNs); }

   private:
    static double mean(const std::vector<double>& v) {
        double s = 0;
        for (const double d : v) s += d;
        return v.empty() ? 0.0 : s / double(v.size());
    }
    static bool unsteady(const std::vector<double>& v) {
        const auto [lo, hi] = std::minmax_element(v.begin(), v.end());
        return *hi - *lo > kSpread * mean(v);
    }
    Action end(Action a) {
        running_ = false;
        return a;
    }
    Action decide() {
        if (unsteady(there_)) return end(Action::KeepAutofocus);
        return end(mean(there_) > mean(here_) * kGain ? Action::KeepInfinity : Action::KeepAutofocus);
    }

    bool running_ = false, moved_ = false;
    float autofocus_ = 0, infinity_ = 0;
    std::uint64_t startNs_ = 0;
    int settled_ = 0;
    std::vector<double> here_, there_;
};

// The focus box in RAW pixels, at least [least] a side, inside the frame, even corners.
inline std::array<std::uint32_t, 4> farFocusRect(double x0, double y0, double x1, double y1, std::uint32_t rawW,
                                                 std::uint32_t rawH, std::uint32_t least = 384) {
    const auto side = [](double a, double b, std::uint32_t size, std::uint32_t atLeast) {
        const double mid = (a + b) / 2;
        const double len = std::min(double(size), std::max(b - a, double(atLeast)));
        const double lo = std::clamp(mid - len / 2, 0.0, double(size) - len);
        return std::array<std::uint32_t, 2>{std::uint32_t(lo) & ~1u, std::uint32_t(len) & ~1u};
    };
    const auto h = side(x0, x1, rawW, least), v = side(y0, y1, rawH, least);
    return {h[0], v[0], h[1], v[1]};  // x, y, width, height
}

// Between the controller (asks) and the session's frame thread (measures).
class FarFocusFeed {
   public:
    void open(const std::array<std::uint32_t, 4>& rect) {
        std::lock_guard<std::mutex> lock(mutex_);
        rect_ = rect;
        readings_.clear();
        stillStarting_.store(false, std::memory_order_relaxed);
        open_.store(true, std::memory_order_relaxed);
    }
    void close() {
        std::lock_guard<std::mutex> lock(mutex_);
        open_.store(false, std::memory_order_relaxed);
        readings_.clear();
        stillStarting_.store(false, std::memory_order_relaxed);
    }
    bool wanted() const { return open_.load(std::memory_order_relaxed); }
    std::array<std::uint32_t, 4> rect() const {
        std::lock_guard<std::mutex> lock(mutex_);
        return rect_;
    }
    void add(const FarFocusReading& r) {
        std::lock_guard<std::mutex> lock(mutex_);
        if (open_.load(std::memory_order_relaxed) && readings_.size() < 64) readings_.push_back(r);
    }
    std::vector<FarFocusReading> take() {
        std::lock_guard<std::mutex> lock(mutex_);
        return std::exchange(readings_, {});
    }
    // A photo has been asked for: the check ends with what it has.
    void noteStill() { stillStarting_.store(open_.load(std::memory_order_relaxed), std::memory_order_relaxed); }
    bool stillStarting() const { return stillStarting_.load(std::memory_order_relaxed); }

   private:
    mutable std::mutex mutex_;
    std::atomic<bool> open_{false}, stillStarting_{false};
    std::array<std::uint32_t, 4> rect_{};
    std::vector<FarFocusReading> readings_;
};

inline FarFocusFeed& farFocusFeed() {
    static FarFocusFeed feed;
    return feed;
}

// The X14U's 1x lens (camera 0 with physical camera 2, or camera 2 alone) has infinity at 0.5 D of its own scale
// (Kotlin: mainLensInfinityDiopters). 0 = no far check: other lenses don't go where they are told, or need none.
inline float farFocusInfinity(bool x14u, const std::string& cameraId, const std::string& physicalId) {
    const bool main = (cameraId == "0" && physicalId == "2") || (cameraId == "2" && (physicalId.empty() || physicalId == "2"));
    return x14u && main ? 0.5f : 0.0f;
}

}  // namespace rawrcam::camera
