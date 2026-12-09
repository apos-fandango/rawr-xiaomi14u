#pragma once
// Night Astro flat calibration (Dec 10): reads viewfinder RAW frames on the CPU while the flat screen is open (never
// otherwise), shows live checks (light even, bright enough, unclipped) and, on the shutter, averages 16 frames, fits
// the lens falloff (rawr::astro_stack::fitFlat) and stores it as <filesDir>/astro_flats/<lensId>_f<100 x f-number>.rflat,
// the file the Astro capture loads for the same lens and aperture.
#include <android/hardware_buffer.h>
#include <media/NdkImage.h>

#include <atomic>
#include <cstdint>
#include <mutex>
#include <string>
#include <vector>

#include "metadata/FrameMetadataSnapshot.h"
#include "rawr/astro_stack/Flat.h"
#include "session/AstroFlatPaths.h"

namespace rawrcam::session {

class AstroFlatSampler {
   public:
    explicit AstroFlatSampler(std::string filesDir) : filesDir_(std::move(filesDir)) {}
    void setCfa(std::uint32_t cfa) { cfa_.store(cfa, std::memory_order_relaxed); }
    // The flat screen opened (live checks) / closed.
    void start();
    void stop();
    // The shutter: average kFrames frames, fit, check and save.
    void capture();
    bool needsSample() const;
    // On the frame thread, before the frame's GPU submission. gpuAcquireFenceFd: the fence the GPU must wait on (-2:
    // the frame can't be used).
    bool sample(AImage* image, AHardwareBuffer* ahb, int acquireFenceFd, std::uint64_t timestampNs,
                const metadata::FrameMetadataSnapshot& metadata, int* gpuAcquireFenceFd);
    // {"active","capturing","frames","target","ok","reason","level","clipped","roughness","tilt","corner","lens",
    //  "aperture","saved","path","error"}
    std::string status() const;

    static constexpr std::uint32_t kFrames = 16;

   private:
    std::string filesDir_;
    std::atomic<std::uint32_t> cfa_{0};
    std::atomic<bool> active_{false}, capturing_{false};
    mutable std::mutex mutex_;
    std::vector<std::uint8_t> packed_;
    rawr::astro_stack::FlatAccumulator acc_;
    rawr::astro_stack::FlatCheck last_;
    std::string lens_, path_, error_;
    float aperture_ = 0;
    bool saved_ = false;
    std::atomic<std::uint64_t> lastLiveNs_{0};
};

}  // namespace rawrcam::session
