#pragma once
#include <spektrafilm/SpektraFilm.h>

#include <condition_variable>
#include <cstdint>
#include <functional>
#include <memory>
#include <mutex>
#include <optional>
#include <thread>
#include <utility>

namespace rawrcam::video {

// X14U (Jan 1, 2027): the film engine recordings use, built ahead on a thread of its own (it takes 1-3 s, after Paulo's
// 36a35cb6) and kept between takes while its film, paper and size still serve. The newest request wins, so stepping
// through recipes builds the last one, not each.
class VideoFilmCache final {
   public:
    using Engine = std::shared_ptr<spektrafilm_native::SpektraFilm>;
    using Look = spektrafilm_native::FilmLook;
    using Build = std::function<Engine(const Look&, uint32_t width, uint32_t height)>;  // blocking; may throw
    using Matches = std::function<bool(const Look&, const Look&)>;
    using Log = std::function<void(const char*)>;
    // [retire]: called before an engine is let go (the GPU must be done with it).
    VideoFilmCache(Build build, Matches matches, std::function<void()> retire, Log log)
        : build_(std::move(build)), matches_(std::move(matches)), retire_(std::move(retire)), log_(std::move(log)) {}
    ~VideoFilmCache() { stop(); }
    VideoFilmCache(const VideoFilmCache&) = delete;
    VideoFilmCache& operator=(const VideoFilmCache&) = delete;

    // Builds an engine for this unless the one at hand serves. Returns at once.
    void prepare(const Look& look, uint32_t width, uint32_t height);
    // The engine for this, built now if need be (waits for a build under way). Null when it can't be built.
    Engine take(const Look& look, uint32_t width, uint32_t height);
    // Lets the engine go and forgets what was asked for (leaving Video, film off).
    void drop();
    // Ends the thread; prepare() does nothing afterwards.
    void stop();

   private:
    struct Want {
        Look look{};
        uint32_t width = 0, height = 0;
    };
    bool serves(const Want& want) const {
        return engine_ && matches_(have_.look, want.look) && have_.width >= want.width && have_.height >= want.height;
    }
    void loop();

    Build build_;
    Matches matches_;
    std::function<void()> retire_;
    Log log_;
    std::mutex mutex_;
    std::condition_variable changed_;
    std::thread worker_;
    std::optional<Want> want_;  // what the worker is to build next
    bool building_ = false, stop_ = false;
    uint64_t dropped_ = 0;      // a build that began before a drop is not kept
    Engine engine_;
    Want have_{};
};

}  // namespace rawrcam::video
