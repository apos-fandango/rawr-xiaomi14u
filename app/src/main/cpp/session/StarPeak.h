#pragma once
// X14U Night star peaking (Dec 18): how sharp each star in the focus loupe is, measured on the full-resolution RAW
// of the loupe area (viewfinder frames averaged). Pure C++ (no Android), so the host test runs it on DNGs.
//
// The measure is a star's concentration S = sum(f^2) / (sum f)^2 over its aperture (f: light above the background on a
// 2x2 box sum of the CFA mosaic: every box holds R, G, G and B, so no colour pattern and full sampling). S is one over
// the star's effective area: higher = sharper, and it changes twice as fast with focus as the star's radius does. The
// noise's own share of sum(f^2) (n x noise^2) is taken off, so a fainter frame doesn't read as a softer star.
// Stars are followed from one measurement to the next; each keeps the highest S it has had since the loupe box was
// placed. quality = S now / S best: 1 = as sharp as that star has been. A ring only on stars measured well enough
// (signal to noise), never on a hot pixel (a single bright pixel).
//
// Near the best focus S hardly changes (Dec 18 host test: about 2% within the 1x's sharp zone of +-0.07 D, less than a
// viewfinder reading's noise), so "as sharp as it has been" alone would show green over +-0.2 D. Each reading is kept
// with the lens position it was taken at; once the readings run past the sharpest point on both sides, a fit finds that
// point: a star's area 1/S grows with the square of the focus error, A = a_star + b (D - D0)^2, b and D0 shared by all
// stars (all at infinity, the same blur). Then the colour follows the distance to D0 (green within 0.03 D).
#include <cmath>
#include <cstdint>
#include <limits>
#include <vector>

namespace rawrcam::starpeak {

struct StarReading {
    int id = 0;
    float x = 0, y = 0;     // centre, crop pixels (full resolution)
    float hfr = 0;          // half-flux radius now, pixels (the ring's size)
    float s = 0;            // concentration now (smoothed)
    float best = 0;         // highest since the box was placed
    float worst = 0;        // lowest seen
    float snr = 0;          // flux / noise in the aperture
    float quality = 0;      // s / best (0..1)
    float colour = 0;       // 0 red .. 0.5 yellow .. 1 green: by the fit when there is one, else by quality
    bool ring = false;      // measured well enough to show
    bool compared = false;  // seen clearly softer at some point (worst <= best / kComparedRatio)
    bool saturated = false;
};

struct StarPeakParams {
    int maxStars = 24;
    float detectSigma = 6.0f;  // a candidate peak over the background, in noise sigmas (box-summed plane)
    float ringSnr = 30.0f;     // aperture flux / noise for a ring (S's noise is about 2.2 / SNR of its value)
    int aperture = 10;         // radius, pixels (covers ~0.3 D of defocus on the 1x at f/1.63)
    float matchPx = 5.0f;      // a star found again within this of where it was
    int dropAfter = 30;        // measurements unseen before a star is forgotten (it fades when far out of focus)
    float smoothing = 0.5f;    // weight of the new S in the running value
    float hotHfr = 0.95f;      // HFR under this: a single pixel (hot pixel), no ring
    float greenD = 0.03f;      // with a fit: green within this of the sharpest point (dioptres)
    float redD = 0.15f;        // ... red from this far
    float fitMaxErrD = 0.02f;  // a fit counts when its sharpest point is known to this (one sigma, dioptres)
};

// The sharpest focus found by the fit over all stars' readings.
struct FocusFit {
    bool valid = false;
    float d0 = 0;      // dioptres (the lens scale the readings were given in)
    float errD = 0;    // one sigma
    float b = 0;       // area growth per dioptre squared (pixels^2 / D^2, box plane)
    int points = 0, stars = 0;
    float minD = 0, maxD = 0;
};

class StarPeakTracker {
   public:
    explicit StarPeakTracker(StarPeakParams p = {}) : p_(p) {}
    void reset();
    // The lens moved: running values start over from the next reading (the best so far stays).
    void lensMoved();
    // One averaged crop: black-subtracted CFA mosaic, row-major w x h (origin on an even sensor pixel).
    // clip: the white level above black (saturation); 0 = unknown.
    // focusD: where the lens was for these frames (dioptres; NaN: unknown, no fit point).
    void measure(const float* cfa, int w, int h, float clip, float focusD = std::numeric_limits<float>::quiet_NaN());
    const FocusFit& fit() const { return fit_; }
    const std::vector<StarReading>& stars() const { return stars_; }
    int measurements() const { return measurements_; }
    // Diagnostics: the latest background and noise of the box-summed plane, stars detected this time.
    float background() const { return background_; }
    float noise() const { return noise_; }
    int detected() const { return detected_; }
    const StarPeakParams& params() const { return p_; }

    static constexpr float kComparedRatio = 1.15f;

   private:
    struct Point {
        float d, area, weight;
    };
    struct Track {
        StarReading r;
        std::vector<Point> points;
        int missed = 0;
        bool fresh = true;  // no running value yet (new, or the lens moved)
    };
    StarPeakParams p_;
    std::vector<Track> tracks_;
    std::vector<StarReading> stars_;
    std::vector<float> box_;
    int nextId_ = 1;
    int measurements_ = 0;
    float background_ = 0, noise_ = 0;
    int detected_ = 0;
    FocusFit fit_;
    void refit();
};

}  // namespace rawrcam::starpeak
