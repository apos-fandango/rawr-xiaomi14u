#pragma once
// Night Astro flat files (Dec 10), shared by the calibration (session/AstroFlatSampler) and the Astro capture
// (capture/multiframe/mfsr/MfsrCaptureJob): <filesDir>/astro_flats/<lensId>_f<100 x f-number>.rflat, and the "Use flats"
// off marker Settings writes in the same folder.
#include <cctype>
#include <cmath>
#include <string>

namespace rawrcam::session {

inline std::string astroFlatPath(const std::string& filesDir, const std::string& lensId, float aperture) {
    std::string lens;
    for (char c : lensId) lens += (std::isalnum(static_cast<unsigned char>(c)) || c == '.') ? c : '_';
    if (lens.empty()) lens = "lens";
    return filesDir + "/astro_flats/" + lens + "_f" + std::to_string(int(std::lround(aperture * 100.0f))) + ".rflat";
}
inline std::string astroFlatsOffMarker(const std::string& filesDir) { return filesDir + "/astro_flats/off"; }

}  // namespace rawrcam::session
