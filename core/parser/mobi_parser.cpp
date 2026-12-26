#include "mobi_parser.h"

#include <charconv>
#include <cstdio>
#include "palmdb.h"
#include "util/cancel.h"

namespace docucraft {

// Fixed-layout KF8 can store a missing-image icon between the cover and
// RESC, followed by the catalog thumbnail. Keep any referenced artwork,
// including small pages, and fall back to the record scan on unreadable text.
static bool unusedIcon(PalmDb& db, const MobiHeader& h, size_t index) {
    const size_t offset = index - h.firstImage;
    if (!h.fixedLayout || h.version < 8 || h.coverOffset == UINT32_MAX ||
        offset != size_t(h.coverOffset) + 1 || offset + 2 != h.thumbnailOffset ||
        db.read(index + 1, 4) != "RESC") return false;
    std::string text;
    if (decompressMobiText(db, h, &text) != INK_OK) return false;
    constexpr std::string_view prefix = "kindle:embed:";
    bool hasReferences = false;
    for (size_t pos = 0; (pos = text.find(prefix, pos)) != std::string::npos;) {
        if (currentJobCancelled()) return false;
        pos += prefix.size();
        uint32_t id = 0;
        auto result = std::from_chars(text.data() + pos, text.data() + text.size(), id, 32);
        if (result.ec != std::errc{} || id == offset + 1) return false;
        hasReferences = true;
    }
    return hasReferences;
}

ink_status_t parseMobi(const std::filesystem::path& path, ComicDocument* doc, Logger* log,
                       bool allowEmpty) {
    if (!doc) return INK_ERR_INVALID_OPTIONS;
    PalmDb db;
    MobiHeader h;
    auto status = openPalmDb(path, &db);
    if (status != INK_OK) return status;
    status = parseMobiHeader(db, &h);
    if (status != INK_OK) return status;

    ComicDocument pages;
    pages.title = h.title.empty() ? path.stem().u8string() : h.title;
    for (size_t i = h.firstImage; i < db.count(); ++i) {
        if (currentJobCancelled()) return INK_ERR_CANCELLED;
        const auto ext = palm::imageExtension(db.read(i, 12));
        if (!ext) continue;
        if (i - h.firstImage == h.thumbnailOffset || unusedIcon(db, h, i)) continue;
        auto bytes = db.read(i);
        if (bytes.empty()) continue;
        ComicPage page;
        page.data.assign(bytes.begin(), bytes.end());
        char name[32];
        std::snprintf(name, sizeof(name), "image_%04zu%s", pages.pages.size() + 1, ext);
        page.filename = name;
        pages.pages.push_back(std::move(page));
    }
    if (currentJobCancelled()) return INK_ERR_CANCELLED;
    if (pages.pages.empty() && !allowEmpty) {
        if (log) log->log(LogLevel::Error, "mobi", "no images found in MOBI file");
        return INK_ERR_PARSE;
    }
    *doc = std::move(pages);
    return INK_OK;
}
}  // namespace docucraft
