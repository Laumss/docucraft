#include "font_discovery.h"
#include "cli_args.h"

#include <cctype>
#include <filesystem>

namespace cli {
std::string lower(std::string text) {
    for (char& c : text) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    return text;
}

void resolveFonts(Args& a) {
    if (a.printMode || a.detectMode || !a.annotationPacket.empty() || !a.extractDir.empty() ||
        a.preview == Preview::Pdf || a.preview == Preview::Comic || a.bookMode == BookMode::Comic)
        return;
    const auto ext = lower(std::filesystem::u8path(a.input).extension().u8string());
    if (a.preview == Preview::None && (ext == ".cbz" || ext == ".zip" ||
        (ext == ".pdf" && a.pdfMode == "raster"))) return;
    auto resolve = [](std::string& path, const std::string& family, bool primary = false) {
        if (!path.empty() || family.empty()) return;
        path = fontFile(family, primary);
        if (!path.empty())
            std::fprintf(stderr, "resolved font family '%s' -> %s\n", family.c_str(), path.c_str());
        else
            std::fprintf(stderr, "could not resolve font family '%s'\n", family.c_str());
    };
    resolve(a.font, a.fontFamily, true);
    resolve(a.fontSans, a.fontSansFamily);
    resolve(a.fontKai, a.fontKaiFamily);
    resolve(a.fontFallback, a.fontFallbackFamily);
    if (a.fontFallback.empty()) {
        for (const char* family : {"AR UDJingxihei", "Microsoft YaHei", "SimSun",
                                   "Arial Unicode MS", "Noto Sans CJK SC", "WenQuanYi Zen Hei"}) {
            a.fontFallback = fontFile(family);
            if (!a.fontFallback.empty()) break;
        }
    }
    // Explicit file paths always take precedence. On a desktop without the
    // requested system font, try a usable local face before giving up.
    if (a.font.empty() && a.preview == Preview::None) {
        a.font = a.fontFallback;
        for (const char* family : {"DejaVu Sans", "Segoe UI", "Arial", "Liberation Sans"}) {
            if (!a.font.empty()) break;
            a.font = fontFile(family);
        }
        if (!a.font.empty()) std::fprintf(stderr, "using system font: %s\n", a.font.c_str());
    }
}
}  // namespace cli
