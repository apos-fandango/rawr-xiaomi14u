#include "video/VideoFilmCache.h"

#include <exception>
#include <string>
#include <utility>

namespace rawrcam::video {

void VideoFilmCache::prepare(const Look& look, uint32_t width, uint32_t height) {
    if (!width || !height) return;
    {
        std::lock_guard<std::mutex> lock(mutex_);
        const Want want{look, width, height};
        if (stop_) return;
        if (serves(want)) {
            want_.reset();
            return;
        }
        want_ = want;
        if (!worker_.joinable()) worker_ = std::thread([this] { loop(); });
    }
    changed_.notify_all();
}

VideoFilmCache::Engine VideoFilmCache::take(const Look& look, uint32_t width, uint32_t height) {
    const Want want{look, width, height};
    prepare(look, width, height);
    std::unique_lock<std::mutex> lock(mutex_);
    changed_.wait(lock, [&] { return stop_ || serves(want) || (!want_ && !building_); });
    return serves(want) ? engine_ : nullptr;
}

void VideoFilmCache::drop() {
    Engine old;
    {
        std::lock_guard<std::mutex> lock(mutex_);
        want_.reset();
        ++dropped_;
        old = std::move(engine_);
        engine_.reset();
        have_ = {};
    }
    changed_.notify_all();
    if (old && retire_) retire_();
}

void VideoFilmCache::stop() {
    {
        std::lock_guard<std::mutex> lock(mutex_);
        stop_ = true;
        want_.reset();
    }
    changed_.notify_all();
    if (worker_.joinable()) worker_.join();
    drop();
}

void VideoFilmCache::loop() {
    std::unique_lock<std::mutex> lock(mutex_);
    for (;;) {
        changed_.wait(lock, [this] { return stop_ || want_.has_value(); });
        if (stop_) return;
        const Want want = *want_;
        want_.reset();
        building_ = true;
        const uint64_t began = dropped_;
        lock.unlock();
        Engine made;
        try {
            made = build_(want.look, want.width, want.height);
        } catch (const std::exception& error) {
            if (log_) log_((std::string("VIDEO_FILM_PREPARE_FAIL ") + error.what()).c_str());
        }
        lock.lock();
        building_ = false;
        Engine old;
        if (made && began == dropped_ && !stop_) {
            old = std::exchange(engine_, std::move(made));
            have_ = want;
        } else {
            old = std::move(made);
        }
        lock.unlock();
        changed_.notify_all();
        if (old && retire_) retire_();
        old.reset();
        lock.lock();
    }
}

}  // namespace rawrcam::video
