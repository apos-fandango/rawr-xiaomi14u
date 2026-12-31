#include "camera/CameraRouting.h"

#include "camera/CameraProfileJson.h"

#include <algorithm>

namespace rawrcam::camera {

namespace {

// Profiles that fail to parse are dropped here; camera_profile_test parses
// every file strictly, so a broken one fails the host tests instead.
std::vector<BuiltInProfile> loadBuiltInProfiles() {
    static const char* const kSources[] = {
#include "camera/BuiltInCameraProfiles.inc"
        nullptr,  // Keeps the array non-empty when there are no profile files.
    };
    std::vector<BuiltInProfile> out;
    for (const char* source : kSources) {
        if (!source) continue;
        if (auto parsed = parseBuiltInProfile(source)) out.push_back(std::move(*parsed));
    }
    return out;
}

CameraProfile makeGeneric() {
    LensRoute r;
    r.lensId = "1x";
    r.cameraId = "0";
    return {"generic", {r}};
}

bool contains(const std::vector<std::string>& list, const std::string& value) {
    for (const auto& v : list)
        if (v == value) return true;
    return false;
}

}  // namespace

const std::vector<BuiltInProfile>& builtInProfiles() {
    static const std::vector<BuiltInProfile> profiles = loadBuiltInProfiles();
    return profiles;
}

const CameraProfile& builtInCameraProfile(const std::string& profileId) {
    static const CameraProfile generic = makeGeneric();
    for (const auto& p : builtInProfiles())
        if (p.profile.id == profileId) return p.profile;
    return generic;
}

bool isBuiltInProfileId(const std::string& profileId) {
    return profileId == "generic" || builtInCameraProfile(profileId).id == profileId;
}

std::vector<const BuiltInProfile*> matchingBuiltInProfiles(const PropertyReader& property) {
    std::vector<const BuiltInProfile*> exact, fallback;
    const auto model = property("ro.product.model");
    for (const auto& p : builtInProfiles()) {
        if (!model.empty() && contains(p.match.models, model)) {
            exact.push_back(&p);
            continue;
        }
        for (const auto& [name, prefix] : p.match.propertyPrefixes) {
            const auto value = property(name);
            if (!value.empty() && value.rfind(prefix, 0) == 0) {
                fallback.push_back(&p);
                break;
            }
        }
    }
    return exact.empty() ? fallback : exact;
}

ProfileMatch matchBuiltInProfile(const PropertyReader& property) {
    const auto candidates = matchingBuiltInProfiles(property);
    const BuiltInProfile* chosen = nullptr;
    for (const auto* p : candidates) {
        if (!p->isDefault) continue;
        if (chosen) return {};  // Ambiguous defaults must never unlock a root-only mode.
        chosen = p;
    }
    if (!chosen && candidates.size() == 1) chosen = candidates.front();
    if (!chosen) return {};
    const auto model = property("ro.product.model");
    std::string rule = "model";
    if (!contains(chosen->match.models, model)) {
        for (const auto& [name, prefix] : chosen->match.propertyPrefixes) {
            const auto value = property(name);
            if (!value.empty() && value.rfind(prefix, 0) == 0) {
                rule = "property:" + name;
                break;
            }
        }
    }
    return {chosen->profile.id, rule, contains(chosen->match.verifiedModels, model)};
}

std::optional<LensRoute> routeForLens(const CameraProfile& profile, const std::string& lensId) {
    for (const auto& r : profile.lenses)
        if (r.lensId == lensId) return r;
    return std::nullopt;
}

float lensNameFactor(std::string_view name) {
    while (!name.empty() && name.front() == ' ') name.remove_prefix(1);
    while (!name.empty() && name.back() == ' ') name.remove_suffix(1);
    if (name.size() < 2 || (name.back() != 'x' && name.back() != 'X')) return 0.0f;
    name.remove_suffix(1);
    double value = 0.0, place = 0.0;   // place: of the next decimal, 0 before the point
    if (name.front() == '.' || name.back() == '.') return 0.0f;
    for (const char c : name) {
        if (c == '.' && place == 0.0) {
            place = 0.1;
        } else if (c < '0' || c > '9') {
            return 0.0f;
        } else if (place > 0.0) {
            value += (c - '0') * place;
            place *= 0.1;
        } else {
            value = value * 10.0 + (c - '0');
        }
    }
    return static_cast<float>(value);
}

void markInSensorZooms(CameraProfile& profile) {
    const auto sensor = [](const LensRoute& r) -> const std::string& {
        return r.physicalCameraId.empty() ? r.cameraId : r.physicalCameraId;
    };
    for (auto& lens : profile.lenses) {
        lens.inSensorZoom = 1.0f;
        const float factor = lensNameFactor(lens.lensId);
        if (!(factor > 0.0f)) continue;
        for (const auto& wider : profile.lenses) {
            const float other = lensNameFactor(wider.lensId);
            if (other > 0.0f && other < factor && sensor(wider) == sensor(lens))
                lens.inSensorZoom = std::max(lens.inSensorZoom, factor / other);
        }
    }
}

LensRoute routeForCameraId(const CameraProfile& profile, const std::string& cameraId) {
    for (const auto& r : profile.lenses)
        if (r.cameraId == cameraId && r.physicalCameraId.empty()) return r;
    LensRoute adHoc;
    adHoc.lensId = "1x";
    adHoc.cameraId = cameraId;
    return adHoc;
}

}  // namespace rawrcam::camera
