#include "session/SceneMotionFeed.h"

#include <android/log.h>
#include <android/looper.h>
#include <android/sensor.h>
#include <pthread.h>

#include <algorithm>
#include <cmath>
#include <ctime>
#include <deque>
#include <thread>
#include <utility>

namespace rawrcam::session {
namespace {
constexpr const char* kTag = "RawrCamCameraNDK";
constexpr std::int64_t kIdleNs = 2'000'000'000;
std::int64_t bootNs() {
    timespec t{};
    clock_gettime(CLOCK_BOOTTIME, &t);
    return std::int64_t(t.tv_sec) * 1'000'000'000 + t.tv_nsec;
}
}  // namespace

// What the frame thread and the worker share; the worker holds its own reference, so it can finish by itself.
struct SceneMotionFeed::Shared {
    std::mutex mutex;
    bool running = false, stop = false, restart = false, fresh = false;
    ALooper* looper = nullptr;
    monitoring::MotionPicture picture;
    std::int64_t pictureNs = 0, offeredNs = 0;
    float pixelsPerRadian = 0.0f, zoom = 1.0f;
    MotionReading reading;

    static void run(std::shared_ptr<Shared> shared);
};

namespace {
// The phone's turn since the worker began, from the gyro.
class TurnTrack {
   public:
    struct Sample {
        std::int64_t ns;
        double x, y;
    };
    void add(const ASensorEvent& e) {
        if (samples.empty() || e.timestamp - samples.back().ns > 100'000'000) {
            samples.assign(1, {e.timestamp, 0.0, 0.0});
            return;
        }
        const Sample& last = samples.back();
        if (e.timestamp <= last.ns) return;
        const double dt = double(e.timestamp - last.ns) * 1e-9;
        samples.push_back({e.timestamp, last.x + double(e.data[0]) * dt, last.y + double(e.data[1]) * dt});
        while (samples.size() > 400) samples.pop_front();
    }
    [[nodiscard]] PhoneTurn at(std::int64_t ns, float pixelsPerRadian) const {
        if (samples.size() < 2 || ns < samples.front().ns || ns > samples.back().ns + 30'000'000) return {};
        const Sample here = place(ns), before = place(ns - 30'000'000);
        const double dt = double(here.ns - before.ns) * 1e-9;
        const float rate = dt > 0.005 ? float(std::hypot(here.x - before.x, here.y - before.y) / dt) : 0.0f;
        return {true, here.x, here.y, pixelsPerRadian, rate};
    }

   private:
    std::deque<Sample> samples;

    [[nodiscard]] Sample place(std::int64_t ns) const {
        const auto after = std::lower_bound(samples.begin(), samples.end(), ns,
                                            [](const Sample& s, std::int64_t t) { return s.ns < t; });
        if (after == samples.end()) return samples.back();
        if (after == samples.begin()) return samples.front();
        const Sample& a = *(after - 1);
        const double f = double(ns - a.ns) / double(after->ns - a.ns);
        return {ns, a.x + (after->x - a.x) * f, a.y + (after->y - a.y) * f};
    }
};
}  // namespace

void SceneMotionFeed::Shared::run(std::shared_ptr<Shared> shared) {
    pthread_setname_np(pthread_self(), "RawrMotion");
    ALooper* looper = ALooper_prepare(ALOOPER_PREPARE_ALLOW_NON_CALLBACKS);
    ALooper_acquire(looper);
    ASensorManager* manager = ASensorManager_getInstanceForPackage("com.rawr.camera");
    const ASensor* gyro = manager ? ASensorManager_getDefaultSensor(manager, ASENSOR_TYPE_GYROSCOPE) : nullptr;
    ASensorEventQueue* queue = gyro ? ASensorManager_createEventQueue(manager, looper, 1, nullptr, nullptr) : nullptr;
    const bool sensing = queue && ASensorEventQueue_enableSensor(queue, gyro) >= 0;
    if (sensing) ASensorEventQueue_setEventRate(queue, gyro, 5'000);
    __android_log_print(ANDROID_LOG_INFO, kTag, "SCENE_MOTION worker=1 gyro=%d", sensing ? 1 : 0);
    {
        std::lock_guard<std::mutex> lock(shared->mutex);
        shared->looper = looper;
    }
    TurnTrack track;
    SceneMotion motion;
    monitoring::MotionPicture picture;
    std::int64_t pictureNs = 0;
    float pixelsPerRadian = 0.0f, zoom = 1.0f;
    bool pending = false;
    std::uint64_t seq = 0, readings = 0, moving = 0, blind = 0, framing = 0;
    for (;;) {
        (void)ALooper_pollOnce(pending ? 4 : 200, nullptr, nullptr, nullptr);
        if (sensing) {
            ASensorEvent events[32];
            for (ssize_t n; (n = ASensorEventQueue_getEvents(queue, events, 32)) > 0;)
                for (ssize_t i = 0; i < n; ++i)
                    if (events[i].type == ASENSOR_TYPE_GYROSCOPE) track.add(events[i]);
        }
        const std::int64_t now = bootNs();
        {
            std::lock_guard<std::mutex> lock(shared->mutex);
            if (shared->stop || now - shared->offeredNs > kIdleNs) {
                shared->running = false;
                shared->looper = nullptr;
                break;
            }
            if (std::exchange(shared->restart, false)) {
                motion.reset();
                pending = false;
            }
            if (std::exchange(shared->fresh, false)) {
                std::swap(picture, shared->picture);
                pictureNs = shared->pictureNs;
                pixelsPerRadian = shared->pixelsPerRadian;
                zoom = shared->zoom;
                pending = true;
            }
        }
        if (!pending) continue;
        // The gyro's samples of that moment may still be on their way.
        const PhoneTurn turn = track.at(pictureNs, pixelsPerRadian);
        if (sensing && !turn.known && now - pictureNs < 120'000'000) continue;
        pending = false;
        if (!motion.offer(picture.luma.data(), picture.width, picture.height, picture.width, pictureNs, zoom, turn)) continue;
        MotionReading reading = motion.last();
        reading.seq = ++seq;
        ++readings;
        if (reading.speed > 0.0f) ++moving;
        if (!turn.known) ++blind;
        if (reading.framing) ++framing;
        if (readings % 150 == 1)
            __android_log_print(ANDROID_LOG_INFO, kTag,
                                "SCENE_MOTION readings=%llu moving=%llu framing=%llu noGyro=%llu turn=%.3f valid=%d speed=%.3f tiles=%d textured=%d "
                                "shakePx=%.1f noise=%.2f",
                                (unsigned long long)readings, (unsigned long long)moving, (unsigned long long)framing,
                                (unsigned long long)blind, double(turn.rate), reading.valid ? 1 : 0, double(reading.speed), reading.tiles, reading.textured,
                                double(reading.shakePx), double(reading.noise));
        std::lock_guard<std::mutex> lock(shared->mutex);
        shared->reading = reading;
    }
    if (queue) {
        if (sensing) ASensorEventQueue_disableSensor(queue, gyro);
        ASensorManager_destroyEventQueue(manager, queue);
    }
    ALooper_release(looper);
    __android_log_print(ANDROID_LOG_INFO, kTag, "SCENE_MOTION worker=0 readings=%llu moving=%llu noGyro=%llu",
                        (unsigned long long)readings, (unsigned long long)moving, (unsigned long long)blind);
}

SceneMotionFeed::SceneMotionFeed() : shared_(std::make_shared<Shared>()) {}

SceneMotionFeed::~SceneMotionFeed() { setWanted(false); }

void SceneMotionFeed::setWanted(bool wanted) noexcept {
    if (wanted_.exchange(wanted, std::memory_order_relaxed) == wanted) return;
    std::lock_guard<std::mutex> lock(shared_->mutex);
    shared_->reading = {};
    shared_->restart = true;
    shared_->fresh = false;
    shared_->stop = !wanted;
    if (!wanted && shared_->looper) ALooper_wake(shared_->looper);
}

void SceneMotionFeed::offer(monitoring::MotionPicture&& picture, std::int64_t bootTimeNs, float pixelsPerRadian, float zoom) {
    if (!wanted()) return;
    std::lock_guard<std::mutex> lock(shared_->mutex);
    std::swap(shared_->picture, picture);
    shared_->pictureNs = bootTimeNs;
    shared_->offeredNs = bootNs();
    shared_->pixelsPerRadian = pixelsPerRadian;
    shared_->zoom = zoom;
    shared_->fresh = true;
    if (shared_->running) {
        if (shared_->looper) ALooper_wake(shared_->looper);
        return;
    }
    shared_->running = true;
    shared_->stop = false;
    shared_->reading = {};
    try {
        std::thread(&Shared::run, shared_).detach();
    } catch (...) {
        shared_->running = false;
    }
}

float SceneMotionFeed::balanceEv(const std::optional<color::rawr_ae::Step>& last, const color::rawr_ae::Settings& settings,
                                 bool held, float zoom) {
    if (!last || held) return heldEv_;
    MotionReading reading;
    {
        std::lock_guard<std::mutex> lock(shared_->mutex);
        reading = shared_->reading;
    }
    // What Balanced would use for the exposure shown now.
    color::rawr_ae::SolveRequest request;
    request.exposure = std::exp2(last->targetLogExposure - double(last->headroomEv));
    request.flickerPeriodNs = settings.flickerPeriodNs;
    request.limits = settings.limits;
    const auto base = color::rawr_ae::solve(request);
    // As far as Fastest goes (user, Dec 25: its noise is fine): past the highest analog ISO (1118 on the 3x) the digital
    // gain the user allows (GAIN) carries on. Beyond both the photo would get darker, so that is the end.
    const double gain = std::exp2(std::clamp(double(settings.limits.maxDigitalGainEv), 0.0, 16.0));
    const float wanted = shutter_.update(reading, bootNs(), double(base.shutterNs),
                                     double(base.iso) * std::exp2(double(base.digitalGainEv)),
                                     double(std::min(settings.limits.isoMax, settings.limits.isoAnalogMax)) * gain, zoom);
    const float ev = heldEv_ = color::rawr_ae::brightestBalanceEv(request, wanted);
    if (ev != loggedEv_) {
        loggedEv_ = ev;
        __android_log_print(ANDROID_LOG_INFO, kTag,
                            "CAMERA_MOTION_SHUTTER ev=%.1f framing=%d speed=%.3f tiles=%d/%d shakePx=%.1f noise=%.2f balancedNs=%lld "
                            "balancedIso=%d analogMax=%d gainMaxEv=%.1f",
                            double(ev), reading.framing ? 1 : 0, double(shutter_.speed()), reading.tiles, reading.textured, double(reading.shakePx),
                            double(reading.noise), (long long)base.shutterNs, base.iso, settings.limits.isoAnalogMax,
                            double(settings.limits.maxDigitalGainEv));
    }
    return ev;
}

void SceneMotionFeed::restart() noexcept {
    shutter_.reset();
    heldEv_ = 0.0f;
    loggedEv_ = -1.0f;
    std::lock_guard<std::mutex> lock(shared_->mutex);
    shared_->reading = {};
    shared_->restart = true;
}

}  // namespace rawrcam::session
