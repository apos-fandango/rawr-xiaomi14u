#pragma once
// X14U movement-aware shutter (Dec 25): BALANCE > Motion on the phone. Viewfinder brightness pictures go in on the frame
// thread; a worker of its own reads the gyro, measures what moves (SceneMotion.h) and keeps the latest reading for auto
// exposure. The worker runs only while pictures arrive (it ends 2 s after the last one).
#include <atomic>
#include <functional>
#include <cstdint>
#include <memory>
#include <mutex>
#include <optional>
#include <string>

#include "color/RawrAutoExposure.h"
#include "monitoring/MotionLuma.h"
#include "session/SceneMotion.h"

namespace rawrcam::session {

class SceneMotionFeed {
   public:
    SceneMotionFeed();
    ~SceneMotionFeed();
    SceneMotionFeed(const SceneMotionFeed&) = delete;
    SceneMotionFeed& operator=(const SceneMotionFeed&) = delete;

    // The user's choice; off drops everything.
    void setWanted(bool wanted) noexcept;
    [[nodiscard]] bool wanted() const noexcept { return wanted_.load(std::memory_order_relaxed); }

    // A frame's picture. bootTimeNs: the middle of its exposure on CLOCK_BOOTTIME (the gyro's clock).
    // logExposure: log2(shutter ns x ISO) it was taken with (0: unknown).
    void offer(monitoring::MotionPicture&& picture, std::int64_t bootTimeNs, float pixelsPerRadian, float zoom,
               double logExposure);

    // How much faster than Balanced the shutter should run now (EV, 0 to 2). Frame thread, under the AE's lock.
    // held: exposure is held (half press), and the shutter with it.
    float balanceEv(const std::optional<color::rawr_ae::Step>& last, const color::rawr_ae::Settings& settings, bool held,
                    float zoom);
    // sendNow: called on the worker after sendRaised(). And where the readings' log goes
    // (numbers only, the last ~2 minutes; in the diagnostic bundle). Set once, before the first picture.
    void setUp(std::function<void()> sendNow, std::string logPath);
    // After the solved exposure was handed over: when the balance rose, the worker sends it at once.
    void sendRaised();
    // A viewfinder frame's shutter: logs how long the faster one took to arrive.
    void noteShutter(double shutterNs) noexcept;
    // A new camera or lens.
    void restart() noexcept;

   private:
    struct Shared;
    std::shared_ptr<Shared> shared_;
    std::atomic<bool> wanted_{false};
    MotionShutter shutter_;
    float heldEv_ = 0.0f;  // the last one given out: a held exposure keeps it
    float loggedEv_ = -1.0f;
    bool raised_ = false;
    std::atomic<double> shownLogExposure_{0.0};  // rawr AE's target, digital gain included
    std::int64_t raisedNs_ = 0;       // when the balance last rose, until a frame shows it
    double raisedFromNs_ = 0.0;       // the shutter it rose from
    std::int64_t raisedPictureNs_ = 0;  // the picture that showed the movement
};

}  // namespace rawrcam::session
