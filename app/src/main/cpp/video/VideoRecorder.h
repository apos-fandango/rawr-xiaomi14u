#pragma once
#include <functional>

#include "diagnostics/timing/GpuTimingTracker.h"
#include "geometry/LensDistortion.h"
#include "video/VideoFilm.h"
#include "video/VideoProcessingResources.h"
namespace rawrcam::video {
class VideoOutput;
class VideoRecorder final {
   public:
    VideoRecorder(VideoProcessingResources& resources, VideoOutput& output) : resources_(resources), output_(output), film_(resources.context_) {}
    void record(VkCommandBuffer command, uint32_t frameSlot, uint32_t imageIndex, uint32_t rawWidth, uint32_t rawHeight,
                const VideoDemosaic::Frame& rawFrame, const std::array<float, 9>& cameraToAp1,
                const tonemap::TonemapParams& params, rawrcam::diagnostics::GpuTimingTracker& timing,
                const VideoProcessingConfig& activeConfig, bool monitorEnabled,
                const std::function<VkCommandBuffer(VkCommandBuffer)>& splitSubmit,
                const std::function<void(VkCommandBuffer, VkImageView, uint32_t, uint32_t)>& sceneMeter,
                const rawrcam::geometry::LensDistortionModel* lensDistortion = nullptr,
                const color::DcpProfilePtr& dcp = {}, float dcpWeight1 = 1.0f, uint32_t lensMirror = 0);
    // X14U (Jan 1): film in video. Set after the output starts, cleared when it stops.
    void setFilm(std::shared_ptr<spektrafilm_native::SpektraFilm> engine, const spektrafilm_native::FilmLook& look,
                 uint32_t fps) {
        film_.set(std::move(engine), look, fps);
        filmLogged_ = false;
    }
    bool filmSet() const noexcept { return film_.on(); }

   private:
    // Undistort for the record crop, cached per calibration and crop.
    rawr::post::StillDistortionCorrection distortionFor(const rawrcam::geometry::LensDistortionModel& lens,
                                                       uint32_t rawWidth, uint32_t rawHeight);
    void recordDynamicRange(VkCommandBuffer command, uint32_t frameSlot, uint32_t width, uint32_t height,
                            rawr::local_tone::ImageRef first, rawr::local_tone::ImageRef second,
                            const std::array<float, 3>& luma);
    struct DistortionCache {
        rawrcam::geometry::LensDistortionModel lens{};
        uint32_t rawWidth = 0, rawHeight = 0, cropX = 0, cropY = 0, cropW = 0, cropH = 0;
        rawr::post::StillDistortionCorrection correction{};
        bool valid = false;
    } distortionCache_;
    VideoProcessingResources& resources_;
    VideoOutput& output_;
    VideoFilm film_;
    bool filmLogged_ = false;
};
}  // namespace rawrcam::video
