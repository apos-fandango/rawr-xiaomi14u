#include "session/SceneMotionFeed.h"

#include <android/log.h>
#include <android/looper.h>
#include <android/sensor.h>
#include <pthread.h>

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <ctime>
#include <deque>
#include <thread>
#include <utility>
#include <vector>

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
    bool running = false, stop = false, restart = false, fresh = false, send = false;
    ALooper* looper = nullptr;
    monitoring::MotionPicture picture;
    std::int64_t pictureNs = 0, offeredNs = 0;
    float pixelsPerRadian = 0.0f, zoom = 1.0f, boostEv = 0.0f;
    MotionReading reading;
    std::string logPath;
    // Its own lock: sending may wait for the camera, and the frame thread must never wait for that.
    std::mutex sendMutex;
    std::function<void()> sendNow;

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
        const Sample here = place(ns);
        return {true, here.x, here.y, pixelsPerRadian};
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
    float pixelsPerRadian = 0.0f, zoom = 1.0f, boostEv = 0.0f;
    bool pending = false;
    std::string logPath;
    // One line per reading, the last ~2 minutes.
    struct Line {
        MotionReading r;
        float zoom, pixelsPerRadian, boostEv;
        std::int64_t doneNs;
    };
    std::vector<Line> lines;
    std::size_t nextLine = 0;
    constexpr std::size_t kLines = 4000;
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
        bool send = false;
        {
            std::lock_guard<std::mutex> lock(shared->mutex);
            send = std::exchange(shared->send, false);
            logPath = shared->logPath;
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
                boostEv = shared->boostEv;
                pending = true;
            }
        }
        if (send) {
            std::lock_guard<std::mutex> lock(shared->sendMutex);
            if (shared->sendNow) shared->sendNow();
        }
        if (!pending) continue;
        // The gyro's samples of that moment may still be on their way.
        const PhoneTurn turn = track.at(pictureNs, pixelsPerRadian);
        if (sensing && !turn.known && now - pictureNs < 120'000'000) continue;
        pending = false;
        if (!motion.offer(picture.luma.data(), picture.width, picture.height, picture.width, pictureNs, zoom, turn, boostEv)) continue;
        MotionReading reading = motion.last();
        reading.seq = ++seq;
        if (lines.size() < kLines) lines.push_back({reading, zoom, pixelsPerRadian, boostEv, bootNs()});
        else lines[nextLine++ % kLines] = {reading, zoom, pixelsPerRadian, boostEv, bootNs()};
        ++readings;
        if (reading.speed > 0.0f) ++moving;
        if (!turn.known) ++blind;
        if (reading.framing) ++framing;
        if (readings % 150 == 1)
            __android_log_print(ANDROID_LOG_INFO, kTag,
                                "SCENE_MOTION readings=%llu moving=%llu framing=%llu noGyro=%llu turnPx=%.1f barPx=%.1f under=%d/%.1f valid=%d speed=%.3f tiles=%d textured=%d "
                                "shakePx=%.1f noise=%.2f",
                                (unsigned long long)readings, (unsigned long long)moving, (unsigned long long)framing,
                                (unsigned long long)blind, double(reading.turnPx), double(reading.barPx),
                                reading.under, double(reading.underPx), reading.valid ? 1 : 0, double(reading.speed), reading.tiles, reading.textured,
                                double(reading.shakePx), double(reading.noise));
        std::lock_guard<std::mutex> lock(shared->mutex);
        shared->reading = reading;
    }
    if (queue) {
        if (sensing) ASensorEventQueue_disableSensor(queue, gyro);
        ASensorManager_destroyEventQueue(manager, queue);
    }
    ALooper_release(looper);
    // The run before is kept as .1, unless this one was only a glance.
    if (!logPath.empty() && lines.size() >= 60) {
        (void)std::rename(logPath.c_str(), (logPath + ".1").c_str());
        if (FILE* f = std::fopen(logPath.c_str(), "w")) {
            std::fputs("pictureMs,doneMs,valid,framing,speed,tiles,textured,shakePx,turnPx,barPx,under,underPx,noise,zoom,pxPerRad,boostEv\n", f);
            const std::size_t first = lines.size() < kLines ? 0 : nextLine % kLines;
            for (std::size_t i = 0; i < lines.size(); ++i) {
                const Line& l = lines[(first + i) % lines.size()];
                std::fprintf(f, "%.1f,%.1f,%d,%d,%.3f,%d,%d,%.2f,%.2f,%.2f,%d,%.2f,%.2f,%.2f,%.0f,%.2f\n", double(l.r.timestampNs) / 1e6,
                             double(l.doneNs) / 1e6, l.r.valid ? 1 : 0, l.r.framing ? 1 : 0, double(l.r.speed), l.r.tiles, l.r.textured,
                             double(l.r.shakePx), double(l.r.turnPx), double(l.r.barPx), l.r.under, double(l.r.underPx),
                             double(l.r.noise), double(l.zoom), double(l.pixelsPerRadian), double(l.boostEv));
            }
            std::fclose(f);
        }
    }
    __android_log_print(ANDROID_LOG_INFO, kTag, "SCENE_MOTION worker=0 readings=%llu moving=%llu noGyro=%llu",
                        (unsigned long long)readings, (unsigned long long)moving, (unsigned long long)blind);
}

SceneMotionFeed::SceneMotionFeed() : shared_(std::make_shared<Shared>()) {}

SceneMotionFeed::~SceneMotionFeed() {
    setWanted(false);
    std::lock_guard<std::mutex> lock(shared_->sendMutex);
    shared_->sendNow = {};
}

void SceneMotionFeed::setUp(std::function<void()> sendNow, std::string logPath) {
    {
        std::lock_guard<std::mutex> lock(shared_->sendMutex);
        shared_->sendNow = std::move(sendNow);
    }
    std::lock_guard<std::mutex> lock(shared_->mutex);
    shared_->logPath = std::move(logPath);
}

void SceneMotionFeed::sendRaised() {
    if (!std::exchange(raised_, false)) return;
    std::lock_guard<std::mutex> lock(shared_->mutex);
    shared_->send = true;
    if (shared_->looper) ALooper_wake(shared_->looper);
}

void SceneMotionFeed::noteShutter(double shutterNs) noexcept {
    if (raisedNs_ == 0) return;
    const std::int64_t now = bootNs();
    if (shutterNs < 0.8 * raisedFromNs_) {
        __android_log_print(ANDROID_LOG_INFO, kTag, "CAMERA_MOTION_APPLIED afterRaiseMs=%.0f afterPictureMs=%.0f shutterNs=%.0f",
                            double(now - raisedNs_) / 1e6, double(now - raisedPictureNs_) / 1e6, shutterNs);
        raisedNs_ = 0;
    } else if (now - raisedNs_ > 2'000'000'000) {
        raisedNs_ = 0;
    }
}

void SceneMotionFeed::setWanted(bool wanted) noexcept {
    if (wanted_.exchange(wanted, std::memory_order_relaxed) == wanted) return;
    std::lock_guard<std::mutex> lock(shared_->mutex);
    shared_->reading = {};
    shared_->restart = true;
    shared_->fresh = false;
    shared_->stop = !wanted;
    if (!wanted && shared_->looper) ALooper_wake(shared_->looper);
}

void SceneMotionFeed::offer(monitoring::MotionPicture&& picture, std::int64_t bootTimeNs, float pixelsPerRadian, float zoom,
                            double logExposure) {
    if (!wanted()) return;
    const double shown = shownLogExposure_.load(std::memory_order_relaxed);
    std::lock_guard<std::mutex> lock(shared_->mutex);
    std::swap(shared_->picture, picture);
    shared_->pictureNs = bootTimeNs;
    shared_->offeredNs = bootNs();
    shared_->pixelsPerRadian = pixelsPerRadian;
    shared_->zoom = zoom;
    shared_->boostEv = shown > 0.0 && logExposure > 0.0 ? float(std::clamp(shown - logExposure, 0.0, double(color::rawr_ae::Controller::kMaxResidualEv))) : 0.0f;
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
    if (last) shownLogExposure_.store(last->targetLogExposure, std::memory_order_relaxed);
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
    if (ev > loggedEv_ && loggedEv_ >= 0.0f) {
        if (loggedEv_ == 0.0f) {
            raisedNs_ = bootNs();
            raisedFromNs_ = double(base.shutterNs);
            raisedPictureNs_ = reading.timestampNs;
        }
        raised_ = true;
    }
    if (ev != loggedEv_) {
        loggedEv_ = ev;
        __android_log_print(ANDROID_LOG_INFO, kTag,
                            "CAMERA_MOTION_SHUTTER ev=%.1f framing=%d ageMs=%.0f speed=%.3f tiles=%d/%d shakePx=%.1f noise=%.2f balancedNs=%lld "
                            "balancedIso=%d analogMax=%d gainMaxEv=%.1f",
                            double(ev), reading.framing ? 1 : 0, double(bootNs() - reading.timestampNs) / 1e6,
                            double(shutter_.speed()), reading.tiles, reading.textured, double(reading.shakePx),
                            double(reading.noise), (long long)base.shutterNs, base.iso, settings.limits.isoAnalogMax,
                            double(settings.limits.maxDigitalGainEv));
    }
    return ev;
}

void SceneMotionFeed::restart() noexcept {
    shownLogExposure_.store(0.0, std::memory_order_relaxed);
    shutter_.reset();
    heldEv_ = 0.0f;
    loggedEv_ = -1.0f;
    raisedNs_ = 0;
    std::lock_guard<std::mutex> lock(shared_->mutex);
    shared_->reading = {};
    shared_->restart = true;
}

}  // namespace rawrcam::session
