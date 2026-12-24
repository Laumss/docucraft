#pragma once

#include <atomic>
#include <chrono>
#include <filesystem>

namespace docucraft {
class StagingArea {
public:
    StagingArea() = default;
    StagingArea(const StagingArea&) = delete;
    StagingArea& operator=(const StagingArea&) = delete;

    bool create(const std::filesystem::path& parent) {
        static std::atomic<uint64_t> next{0};
        const auto stamp = std::chrono::steady_clock::now().time_since_epoch().count();
        for (;;) {
            auto candidate = parent / (".docucraft-" + std::to_string(stamp) + "-" + std::to_string(next++));
            std::error_code ec;
            if (std::filesystem::create_directory(candidate, ec)) {
                dir = std::move(candidate);
                return true;
            }
            if (ec && ec != std::errc::file_exists) return false;
        }
    }
    ~StagingArea() {
        std::error_code ec;
        if (!dir.empty()) std::filesystem::remove_all(dir, ec);
    }
    std::filesystem::path dir;
};

}
