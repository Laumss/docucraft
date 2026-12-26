#include "app_state.h"
#include <docucraft/presets.h>
#include <algorithm>
#include <fstream>
#include <random>
#include <cmath>
#include <limits>
#ifdef _WIN32
#include <windows.h>
#include <bcrypt.h>
#endif

namespace desktop {
std::string hex(const unsigned char* bytes, size_t size) {
    constexpr char digits[] = "0123456789abcdef";
    std::string out;
    for (size_t i = 0; i < size; ++i) {
        out += digits[bytes[i] >> 4];
        out += digits[bytes[i] & 15];
    }
    return out;
}

std::string randomHex(unsigned count) {
    std::vector<unsigned char> bytes(count);
#ifdef _WIN32
    if (BCryptGenRandom(nullptr, bytes.data(), count, BCRYPT_USE_SYSTEM_PREFERRED_RNG) < 0)
        throw std::runtime_error("Cannot generate a device credential");
#else
    std::random_device rng;
    for (auto& byte : bytes) byte = static_cast<unsigned char>(rng());
#endif
    return hex(bytes.data(), count);
}

std::string extension(const std::string& file) {
    auto ext = fs::u8path(file).extension().u8string();
    for (auto& c : ext) if (c >= 'A' && c <= 'Z') c += 'a' - 'A';
    return ext;
}

bool palmBook(const std::string& file) {
    auto ext = extension(file);
    return ext == ".mobi" || ext == ".prc" || ext == ".azw3" || ext == ".kf8";
}

Form::Form() {
    for (int i = 0; i < docucraft::kReadingPresetCount; ++i)
        if (std::string(docucraft::kReadingPresets[i].name) == "publish") applyPreset(i + 1);
}

void Form::applyPreset(int index) {
    preset = index;
    rtl = index == docucraft::kReadingPresetCount + 1;
    if (!index) return;
    const auto& p = rtl ? *docucraft::findReadingPreset("publish") : docucraft::kReadingPresets[index - 1];
    (rtl ? verticalLeading : leading) = p.lineHeight;
    gap = p.paraSpacingEm;
    indent = static_cast<int>(p.indentChars);
    horizontal = std::max<float>(docucraft::kMinHorizontalMarginU, (p.mL + p.mR) / 2);
    vertical = std::max<float>(docucraft::kMinTopBottomMarginU, (p.mT + p.mB) / 2);
}

void Form::select(std::string file) {
    auto previous = extension(input);
    input = std::move(file);
    auto ext = extension(input);
    detected = Mode::Auto;
    if (mode != Mode::Print && (previous != ext || palmBook(input))) {
        if (palmBook(input)) mode = Mode::Auto;
        else if (ext == ".pdf") mode = Mode::Raster;
        else if (ext == ".cbz" || ext == ".zip") mode = Mode::Comic;
        else mode = Mode::Text;
    }
    output = outputName();
}

void Form::identified(const std::string& source, Mode result) {
    if (input != source || !palmBook(input)) return;
    detected = result;
    if (mode == Mode::Auto) output = outputName();
}

std::string Form::outputName() const {
    if (input.empty() || effective() == Mode::Auto) return {};
    auto file = fs::u8path(input);
    if (mode == Mode::Print) {
        if (file.filename().empty()) file = file.parent_path();
        return (file / fs::u8path(file.filename().u8string() + "_print.pdf")).u8string();
    }
    auto suffix = effective() == Mode::Comic ? "_docucraft.cbz" : "_docucraft.pdf";
    return (file.parent_path() / fs::u8path(file.stem().u8string() + suffix)).u8string();
}

NLOHMANN_DEFINE_TYPE_NON_INTRUSIVE_WITH_DEFAULT(Font, family, path)
NLOHMANN_DEFINE_TYPE_NON_INTRUSIVE_WITH_DEFAULT(Pdf, stroke, ink, picture, fill, watermark,
    header, footer, spacing, ocr, ignore, trim, columns, night, landscape, spread, horizontal, vertical)
NLOHMANN_DEFINE_TYPE_NON_INTRUSIVE_WITH_DEFAULT(Comic, dither, tone, margin, spread, split,
    skipBlank, resize, width, height)
NLOHMANN_DEFINE_TYPE_NON_INTRUSIVE_WITH_DEFAULT(Print, paper, layout, dpi)
// Never restore source paths, outputs, job state or a previous book's detected mode.
NLOHMANN_DEFINE_TYPE_NON_INTRUSIVE_WITH_DEFAULT(Form, main, sans, kai, background, pageWidth,
    pageHeight, quality, fontSize, preset, indent, ruling, zh, contrast, stroke, picture,
    horizontal, vertical, leading, verticalLeading, gap, rtl, spread, reverse, night, bookmarks,
    bold, footer, pdf, comic, print, uiScalePercent, language)
NLOHMANN_DEFINE_TYPE_NON_INTRUSIVE_WITH_DEFAULT(LocalPeer, alias, ip, fingerprint, port, useTls)

Settings::Settings(fs::path directory) : root(std::move(directory)), data_(json::object()) {
    fs::create_directories(root);
    std::ifstream in(root / "gui_settings.json", std::ios::binary);
    if (in) {
        auto parsed = json::parse(in, nullptr, false);
        in.close(); // MoveFileEx needs all readers closed before replacing a partial config.
        if (parsed.is_object()) data_ = std::move(parsed);
    }
    if (!data_["deviceId"].is_string() || data_["deviceId"] == "") {
        data_["deviceId"] = randomHex(16);
        save(data_);
    }
}

void Settings::save(json next) {
    const auto path = root / "gui_settings.json";
    auto temp = root / ("settings-" + randomHex(8) + ".tmp");
    try {
        std::ofstream out;
        out.exceptions(std::ios::badbit | std::ios::failbit);
        out.open(temp, std::ios::binary);
        out << next.dump(2);
        out.close();
#ifdef _WIN32
        if (!MoveFileExW(temp.c_str(), path.c_str(), MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH))
            throw std::runtime_error("Cannot replace gui_settings.json");
#else
        fs::rename(temp, path);
#endif
        data_ = std::move(next);
    } catch (...) {
        std::error_code ec;
        fs::remove(temp, ec);
        throw;
    }
}

// Check numeric ranges before nlohmann converts values to narrower fields.
bool validNumbers(const json& object) {
    for (const auto& field : object) {
        if (!field.is_number()) continue;
        auto value = field.get<double>();
        if (!std::isfinite(value) || value < std::numeric_limits<int>::min() ||
            value > std::numeric_limits<int>::max()) return false;
    }
    return true;
}

Form Settings::form() const {
    std::lock_guard lock(mutex_);
    try {
        if (!data_.contains("form")) return {};
        const auto& form = data_.at("form");
        if (!form.is_object() || !validNumbers(form)) return {};
        for (auto& field : form)
            if (field.is_object() && !validNumbers(field)) return {};
        auto f = form.get<Form>();
        if (f.uiScalePercent < 75 || f.uiScalePercent > 150) f.uiScalePercent = 100;
        if (f.language != "zh" && f.language != "en") f.language = "zh";
        const auto& p = f.pdf;
        const auto& c = f.comic;
        auto outside = [](double x, double a, double b) { return x < a || x > b; };
        if (outside(f.indent,0,3) || outside(f.ruling,0,2) || outside(f.zh,0,2) ||
            outside(f.contrast,0,20) || outside(f.picture,-10,20) || outside(f.stroke,0,10) ||
            outside(f.horizontal,0,40) || outside(f.vertical,0,40) ||
            outside(f.leading,1,2.5) || outside(f.verticalLeading,1.5,2) || outside(f.gap,0,2) ||
            outside(p.stroke,0,10) || outside(p.ink,-5,16) || outside(p.picture,-10,20) ||
            outside(p.fill,-10,10) || outside(p.watermark,0,16) || outside(p.spacing,0,3) ||
            outside(p.header,-1,29) || outside(p.footer,-1,29) ||
            outside(p.horizontal,0,40) || outside(p.vertical,0,40) ||
            outside(c.dither,0,2) || outside(c.tone,-10,10) || outside(c.margin,0,25) ||
            outside(c.spread,0,2) || outside(c.split,0,2) || outside(c.width,1,16384) ||
            outside(c.height,1,16384) || outside(f.print.paper,0,2) ||
            outside(f.print.layout,0,2) || outside(f.print.dpi,150,600)) return {};
        if (f.preset < 0 || f.preset > docucraft::kReadingPresetCount + 1 ||
            f.pageWidth < 1 || f.pageWidth > 3200 || f.pageHeight < 1 || f.pageHeight > 3200 ||
            f.fontSize < 18 || f.fontSize > 37 || f.quality < 50 || f.quality > 100) return {};
        return f;
    } catch (const json::exception&) { return {}; }
}

LocalPeer Settings::peer() const {
    std::lock_guard lock(mutex_);
    try {
        if (!data_.contains("localSend") || !validNumbers(data_.at("localSend"))) return {};
        auto peer = data_.at("localSend").get<LocalPeer>();
        if (peer.port < 1 || peer.port > 65535) return {};
        return peer;
    }
    catch (const json::exception&) { return {}; }
}

std::vector<std::string> Settings::tokens() const {
    std::lock_guard lock(mutex_);
    try { return data_.value("tokens", std::vector<std::string>{}); }
    catch (const json::exception&) { return {}; }
}

std::string Settings::deviceId() const {
    std::lock_guard lock(mutex_);
    return data_.at("deviceId");
}

void Settings::saveForm(const Form& form) {
    std::lock_guard lock(mutex_);
    if (data_.contains("form") && data_.at("form") == json(form)) return;
    auto next = data_;
    next["form"] = form;
    save(std::move(next));
}

void Settings::bind(const LocalPeer& peer) {
    std::lock_guard lock(mutex_);
    auto next = data_;
    next["localSend"] = peer;
    save(std::move(next));
}

void Settings::remember(const std::string& token) {
    std::lock_guard lock(mutex_);
    auto next = data_;
    auto& list = next["tokens"];
    if (!list.is_array()) list = json::array();
    list.push_back(token);
    while (list.size() > 16) list.erase(list.begin());
    save(std::move(next));
}
}
