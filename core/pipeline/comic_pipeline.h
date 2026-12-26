#pragma once

#include "pipeline.h"
#include "pipeline/session_cache.h"
#include "render/page_raster.h"
#include <functional>

namespace docucraft {

struct ComicDocument;

bool isComicExtension(const std::string& ext);
// Source images of a CBZ/ZIP, MOBI, EPUB or (comic mode) PDF.
ink_status_t parseComicInput(const std::filesystem::path& in, ComicDocument* doc, Logger* log,
                             bool allowEmpty = false);
// A page with almost no ink (Options::comicSkipBlank drops it).
bool comicPageIsBlank(const Bitmap8& bm);
ink_status_t runComicPipeline(const std::filesystem::path& input,
                         const std::filesystem::path& output,
                         const Options& opts, const char* jobId,
                         ink_progress_cb progressCb, void* progressUserdata,
                         Logger* log, ConvertSession& session);

// Streams finished grayscale sheets to either a CBZ encoder or the preview.
class ComicSheets {
public:
    static bool validOptions(const Options& opts);
    using Sink = std::function<bool(Bitmap8)>;
    ComicSheets(const Options& options, Sink sink) : opts(options), sink_(std::move(sink)) {}
    bool placePage(Bitmap8 page);
    bool flushPending();
    bool hasPending() const { return havePending; }
    // The first `pages` source pages were placed elsewhere: the next page is
    // not the cover (previews of a single page).
    void startAfter(int pages) { placedPages = pages; }
    int spreads = 0;
    int splits = 0;
private:
    bool writeSheet(Bitmap8 sheet);
    const Options& opts;
    Sink sink_;
    bool havePending = false;
    Bitmap8 pending;
    int placedPages = 0;
};

}  // namespace docucraft
