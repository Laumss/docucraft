#include "font_discovery.h"

#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <filesystem>
#include <set>
#include <vector>

#ifdef DOCUCRAFT_HAS_TEXT_MODE
#include <ft2build.h>
#include FT_FREETYPE_H
#endif

namespace cli {
namespace {
namespace fs = std::filesystem;
struct Face {
    std::string family, style, postscript, path;
};

std::vector<Face> scan() {
    std::vector<Face> faces;
    // No user text is passed to the command. Filter the returned records locally.
    FILE* pipe = popen("fc-list -f '%{family[0]}\\t%{style[0]}\\t%{postscriptname}\\t%{file}\\n' 2>/dev/null", "r");
    if (pipe) {
        char* buf = nullptr;
        size_t cap = 0;
        while (getline(&buf, &cap, pipe) > 0) {
            std::string row(buf);
            if (!row.empty() && row.back() == '\n') row.pop_back();
            auto field = [&]() {
                const auto end = row.find('\t');
                if (end == std::string::npos) return std::string{};
                std::string f = row.substr(0, end);
                row.erase(0, end + 1);
                return f;
            };
            Face face{field(), field(), field(), row};
            if (!face.family.empty() && !face.path.empty()) faces.push_back(std::move(face));
        }
        std::free(buf);
        pclose(pipe);
    }
#ifdef DOCUCRAFT_HAS_TEXT_MODE
    if (faces.empty()) {
        FT_Library library{};
        if (FT_Init_FreeType(&library)) return faces;
        std::vector<fs::path> dirs{"/usr/share/fonts", "/usr/local/share/fonts"};
        if (const char* home = std::getenv("HOME")) {
            dirs.push_back(fs::path(home) / ".local/share/fonts");
            dirs.push_back(fs::path(home) / ".fonts");
        }
        for (const auto& dir : dirs) {
            std::error_code ec;
            const auto flags = fs::directory_options::skip_permission_denied;
            for (fs::recursive_directory_iterator it(dir, flags, ec), end;
                 !ec && it != end; it.increment(ec)) {
                if (!it->is_regular_file(ec)) continue;
                const auto ext = lower(it->path().extension().string());
                if (ext != ".ttf" && ext != ".otf" && ext != ".ttc" && ext != ".otc") continue;
                FT_Face face{};
                if (FT_New_Face(library, it->path().c_str(), 0, &face)) continue;
                const char* ps = FT_Get_Postscript_Name(face);
                if (face->family_name)
                    faces.push_back({face->family_name, face->style_name ? face->style_name : "",
                                     ps ? ps : "", it->path().string()});
                FT_Done_Face(face);
            }
        }
        FT_Done_FreeType(library);
    }
#endif
    std::sort(faces.begin(), faces.end(), [](const Face& a, const Face& b) {
        return a.family == b.family ? a.path < b.path : a.family < b.family;
    });
    return faces;
}

const std::vector<Face>& installed() {
    static const auto faces = scan();
    return faces;
}
}  // namespace

std::string fontFile(const std::string& family, bool) {
    const auto query = lower(family);
    std::string best;
    for (const auto& face : installed()) {
        if (lower(face.postscript) == query) return face.path;
        if (lower(face.family) != query) continue;
        const auto style = lower(face.style);
        if (style == "regular" || style == "normal" || style == "book" || style == "roman")
            return face.path;
        if (best.empty()) best = face.path;
    }
    return best;
}

int listFonts(const std::string& filter, bool) {
    const auto query = lower(filter);
    std::set<std::string> families;
    for (const auto& f : installed())
        if (lower(f.family).find(query) != std::string::npos ||
            lower(f.postscript).find(query) != std::string::npos)
            families.insert(f.family);
    std::printf("Total font families: %zu\n", families.size());
    std::string last;
    for (const auto& f : installed()) {
        if (!families.count(f.family)) continue;
        if (f.family != last) std::printf("Family: %s\n", (last = f.family).c_str());
        std::printf("  %s  ps='%s' path='%s'\n", f.style.c_str(), f.postscript.c_str(), f.path.c_str());
    }
    return installed().empty() ? 1 : 0;
}
}  // namespace cli
