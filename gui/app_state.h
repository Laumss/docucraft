#pragma once

#include <filesystem>
#include <mutex>
#include <nlohmann/json.hpp>
#include <optional>
#include <string>
#include <vector>

namespace desktop {
using json = nlohmann::json;
namespace fs = std::filesystem;

enum class Mode { Auto, Text, Raster, Comic, Print };
std::string extension(const std::string& file);
bool validNumbers(const json&);
bool palmBook(const std::string& file);
std::string randomHex(unsigned count);
std::string hex(const unsigned char* bytes, size_t size);

struct Font {
    std::string family, path;
};
struct Pdf {
    int stroke = 0, ink = 0, picture = 0, fill = 0, watermark = 0;
    int header = -1, footer = -1, spacing = 0;
    bool ocr = false, ignore = false, trim = true, columns = false, night = false;
    bool landscape = false, spread = false;
    float horizontal = 13.4f, vertical = 12;
};
struct Comic {
    int dither = 0, tone = 0, margin = 0, spread = 0, split = 0;
    bool skipBlank = true, resize = false;
    int width = 1920, height = 2560;
};
struct Print {
    int paper = 0, layout = 0, dpi = 300;
};
struct Form {
    Form();
    std::string input, output;
    Mode mode = Mode::Text, detected = Mode::Auto;
    Mode effective() const { return mode == Mode::Auto ? detected : mode; }
    void select(std::string file);
    void identified(const std::string& source, Mode result);
    std::string outputName() const;
    void applyPreset(int index);

    int uiScalePercent = 100;
    std::string language = "zh";
    Font main{"FangSong", ""}, sans, kai;
    std::string background;
    int pageWidth = 1920, pageHeight = 2560, quality = 90, fontSize = 22;
    int preset = 0, indent = 2, ruling = 1, zh = 0, contrast = 2, stroke = 0, picture = 0;
    float horizontal = 13.4f, vertical = 12, leading = 1.6f, verticalLeading = 1.8f, gap = 0.5f;
    bool rtl = false, spread = false, reverse = false, night = false;
    bool bookmarks = true, bold = true, footer = false;
    Pdf pdf;
    Comic comic;
    Print print;
};

struct LocalPeer {
    std::string alias, ip, fingerprint;
    int port = 53317;
    bool useTls = true;
};

class Settings {
public:
    explicit Settings(fs::path directory);
    const fs::path root;
    Form form() const;
    LocalPeer peer() const;
    std::vector<std::string> tokens() const;
    std::string deviceId() const;
    void saveForm(const Form&);
    void bind(const LocalPeer&);
    void remember(const std::string& token);
private:
    mutable std::mutex mutex_;
    json data_;
    void save(json next);
};
}
