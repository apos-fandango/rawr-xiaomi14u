#include "develop/HotPixelMemory.h"

#include <sys/stat.h>

#include <algorithm>
#include <cctype>
#include <cstdio>
#include <iterator>
#include <cstring>
#include <map>
#include <mutex>
#include <unordered_map>
#include <unordered_set>

namespace rawrcam::develop::HotPixelMemory {
namespace {

constexpr std::uint32_t kMagic = 0x4d504852u;  // "RHPM"
constexpr std::uint32_t kVersion = 1;
// Dec 30: warm sites learned until then may be thin bright details of daylight merges (magenta dashes); the old lists are not
// read any more and the next merge starts a new one. HotPixelTeach.kt counts by the same numbers.
constexpr std::uint32_t kWarmVersion = 2;
constexpr const char* kWarmExt = ".warm";
constexpr std::size_t kMaxSites = 400000;      // past this, sites seen once are dropped

struct Store {
    bool loaded = false;
    bool onDisk = false;  // saved or loaded from its file: if the file goes (Settings → Forget), so do the sites
    std::unordered_map<std::uint32_t, std::uint16_t> hits;  // y * width + x -> photos it stood out in
};

std::mutex gMutex;
std::map<std::string, Store> gStores;
std::string gFilesDir;

std::string storePath(const std::string& filesDir, const std::string& cameraId, std::uint32_t w, std::uint32_t h,
                      const char* ext = ".bin");

bool fileExists(const std::string& path) {
    struct stat st {};
    return ::stat(path.c_str(), &st) == 0;
}

std::string sanitize(const std::string& s) {
    std::string out;
    for (char c : s) out += (std::isalnum(static_cast<unsigned char>(c)) || c == '.') ? c : '_';
    return out.empty() ? "camera" : out;
}

std::uint32_t versionOf(const std::string& path) {
    const std::string ext = kWarmExt;
    return path.size() >= ext.size() && path.compare(path.size() - ext.size(), ext.size(), ext) == 0 ? kWarmVersion : kVersion;
}

void load(const std::string& path, std::uint32_t w, std::uint32_t h, Store& st) {
    st.loaded = true;
    FILE* f = std::fopen(path.c_str(), "rb");
    if (!f) return;
    st.onDisk = true;
    std::uint32_t head[5] = {};
    if (std::fread(head, sizeof(std::uint32_t), 5, f) == 5 && head[0] == kMagic && head[1] == versionOf(path) &&
        head[2] == w && head[3] == h && head[4] <= kMaxSites * 2) {
        for (std::uint32_t i = 0; i < head[4]; ++i) {
            std::uint32_t idx = 0;
            std::uint16_t n = 0;
            if (std::fread(&idx, sizeof idx, 1, f) != 1 || std::fread(&n, sizeof n, 1, f) != 1) break;
            if (idx < std::uint64_t(w) * h) st.hits[idx] = n;
        }
    }
    std::fclose(f);
}

void save(const std::string& dir, const std::string& path, std::uint32_t w, std::uint32_t h, const Store& st) {
    ::mkdir(dir.c_str(), 0700);
    const std::string tmp = path + ".tmp";
    FILE* f = std::fopen(tmp.c_str(), "wb");
    if (!f) return;
    const std::uint32_t head[5] = {kMagic, versionOf(path), w, h, std::uint32_t(st.hits.size())};
    bool ok = std::fwrite(head, sizeof(std::uint32_t), 5, f) == 5;
    for (const auto& [idx, n] : st.hits) {
        if (!ok) break;
        ok = std::fwrite(&idx, sizeof idx, 1, f) == 1 && std::fwrite(&n, sizeof n, 1, f) == 1;
    }
    std::fclose(f);
    if (!ok || std::rename(tmp.c_str(), path.c_str()) != 0) std::remove(tmp.c_str());
}

// The store for [path], loaded on first use; emptied when its file was deleted since (Forget in Settings).
Store& storeFor(const std::string& path, std::uint32_t w, std::uint32_t h) {
    Store& st = gStores[path];
    if (st.loaded && st.onDisk && !fileExists(path)) {
        st.hits.clear();
        st.onDisk = false;
    }
    if (!st.loaded) load(path, w, h, st);
    return st;
}

std::string storePath(const std::string& filesDir, const std::string& cameraId, std::uint32_t w, std::uint32_t h,
                      const char* ext) {
    return filesDir + "/hot_pixels/" + sanitize(cameraId) + "_" + std::to_string(w) + "x" + std::to_string(h) + ext;
}

}  // namespace

std::vector<std::int32_t> learn(const std::string& filesDir, const std::string& cameraId, std::uint32_t width,
                                std::uint32_t height, const std::vector<std::int32_t>& candidates, int minHits,
                                int weight) {
    std::vector<std::int32_t> out;
    if (filesDir.empty() || width == 0 || height == 0) return out;
    const std::string dir = filesDir + "/hot_pixels";
    const std::string path = storePath(filesDir, cameraId, width, height);
    std::lock_guard<std::mutex> lock(gMutex);
    Store& st = storeFor(path, width, height);
    const int add = std::max(weight, 1);
    bool changed = false;
    for (std::size_t i = 0; i + 1 < candidates.size(); i += 2) {
        const std::int32_t x = candidates[i], y = candidates[i + 1];
        if (x < 0 || y < 0 || std::uint32_t(x) >= width || std::uint32_t(y) >= height) continue;
        auto& n = st.hits[std::uint32_t(y) * width + std::uint32_t(x)];
        n = std::uint16_t(std::min<int>(int(n) + add, 0xffff));
        changed = true;
    }
    if (st.hits.size() > kMaxSites)
        for (auto it = st.hits.begin(); it != st.hits.end();) it = it->second < 2 ? st.hits.erase(it) : std::next(it);
    if (changed) {
        save(dir, path, width, height, st);
        st.onDisk = fileExists(path);
    }
    for (const auto& [idx, n] : st.hits)
        if (n >= minHits) {
            out.push_back(std::int32_t(idx % width));
            out.push_back(std::int32_t(idx / width));
        }
    return out;
}

void setFilesDir(const std::string& filesDir) {
    std::lock_guard<std::mutex> lock(gMutex);
    gFilesDir = filesDir;
}

std::string filesDir() {
    std::lock_guard<std::mutex> lock(gMutex);
    return gFilesDir;
}

std::vector<std::int32_t> known(const std::string& cameraId, std::uint32_t width, std::uint32_t height, int minHits) {
    std::vector<std::int32_t> out;
    std::lock_guard<std::mutex> lock(gMutex);
    if (gFilesDir.empty() || width == 0 || height == 0) return out;
    const std::string path = storePath(gFilesDir, cameraId, width, height);
    const Store& st = storeFor(path, width, height);
    for (const auto& [idx, n] : st.hits)
        if (n >= minHits) {
            out.push_back(std::int32_t(idx % width));
            out.push_back(std::int32_t(idx / width));
        }
    return out;
}

void learnWarm(const std::string& cameraId, std::uint32_t width, std::uint32_t height,
               const std::vector<std::int32_t>& sites) {
    std::lock_guard<std::mutex> lock(gMutex);
    if (gFilesDir.empty() || width == 0 || height == 0 || sites.size() < 2) return;
    const std::string path = storePath(gFilesDir, cameraId, width, height, kWarmExt);
    Store& st = storeFor(path, width, height);
    // One sighting per site per merge: a merge lists a site more than once when two cluster centres share a member
    // (user's first merge, Dec 21: 267 sites "known" after one merge).
    std::unordered_set<std::uint32_t> seen;
    seen.reserve(sites.size() / 2);
    for (std::size_t i = 0; i + 1 < sites.size(); i += 2) {
        const std::int32_t x = sites[i], y = sites[i + 1];
        if (x < 0 || y < 0 || std::uint32_t(x) >= width || std::uint32_t(y) >= height) continue;
        if (!seen.insert(std::uint32_t(y) * width + std::uint32_t(x)).second) continue;
        auto& n = st.hits[std::uint32_t(y) * width + std::uint32_t(x)];
        n = std::uint16_t(std::min<int>(int(n) + 1, 0xffff));
    }
    if (st.hits.size() > kMaxSites)
        for (auto it = st.hits.begin(); it != st.hits.end();) it = it->second < 2 ? st.hits.erase(it) : std::next(it);
    save(gFilesDir + "/hot_pixels", path, width, height, st);
    st.onDisk = fileExists(path);
}

std::vector<std::int32_t> knownWarm(const std::string& cameraId, std::uint32_t width, std::uint32_t height, int minHits) {
    std::vector<std::int32_t> out;
    std::lock_guard<std::mutex> lock(gMutex);
    if (gFilesDir.empty() || width == 0 || height == 0) return out;
    const std::string path = storePath(gFilesDir, cameraId, width, height, kWarmExt);
    const Store& st = storeFor(path, width, height);
    for (const auto& [idx, n] : st.hits)
        if (n >= minHits) {
            out.push_back(std::int32_t(idx % width));
            out.push_back(std::int32_t(idx / width));
        }
    return out;
}

std::string teachFlagPath(const std::string& filesDir) { return filesDir + "/hot_pixels/teach"; }
bool teachArmed(const std::string& filesDir) { return !filesDir.empty() && fileExists(teachFlagPath(filesDir)); }
std::string teachResultPath(const std::string& filesDir) { return filesDir + "/hot_pixels/teach_result"; }

}  // namespace rawrcam::develop::HotPixelMemory
