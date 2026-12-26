#ifndef DOCUCRAFT_OCR_PDF_OCR_H_
#define DOCUCRAFT_OCR_PDF_OCR_H_

// OCR for PDF pages without a text layer, shared by the page-image (raster)
// and text-reflow paths. Pages are rendered at kOcrDpi, recognized on a
// thread pool (ocr/ppocr.h) and the results are kept per source document in
// a small disk cache, so a second conversion of the same file, in either
// mode, reuses them. The results are injected into the page's structured
// text, so every text-based step downstream (seams, columns, line spacing,
// text layer, paragraphs, tables) treats them like a native text layer.

#include <cstdint>
#include <filesystem>
#include <functional>
#include <map>
#include <string>
#include <vector>

#include <mupdf/fitz.h>

#include "logger.h"

namespace docucraft {

struct PdfOcrChar {
    uint32_t c = 0;
    float x0 = 0, x1 = 0;          // page points
};

struct PdfOcrLine {
    float baseline = 0, size = 0;  // page points
    std::vector<PdfOcrChar> chars;
};

struct PdfOcrPage {
    std::vector<PdfOcrLine> lines;
};

using PdfOcrText = std::map<int, PdfOcrPage>;   // source page index -> lines

struct PdfOcrRequest {
    // Recognize pages missing from the cache. Without it only cached
    // results are returned (text reflow after an earlier OCR run).
    bool compute = false;
    // Every page counts as text-less (Options::pdfIgnoreText).
    bool ignoreText = false;
    std::string identity;            // source file identity, cache key
    std::filesystem::path cacheDir;  // empty: no disk cache
    int threads = 1;
    // Only these source pages (previews, --pdf-max-output-pages); empty = all.
    std::vector<int> pages;
    const char* jobId = nullptr;     // cancellation
    std::function<void(int done, int total)> progress;
    // Owner-thread work that can overlap recognition of an enqueued page.
    std::function<void(int page)> onSubmitted;
    // Optional per-page progress, called on OCR workers after detection and
    // before every four-line batch. Callers must be thread-safe.
    std::function<void(int page, int firstLine)> lineProgress;
};

// Pages with fewer visible characters than this count as text-less.
constexpr int kOcrMaxSourceChars = 10;

// Fills `out` with OCR lines for text-less pages. Returns false when the job
// was cancelled; OCR being unavailable is logged and returns true.
bool preparePdfOcr(fz_context* ctx, fz_document* doc, const PdfOcrRequest& request,
                   Logger* log, PdfOcrText* out);

// Same, opening `input` with its own MuPDF context.
bool preparePdfOcr(const std::filesystem::path& input, const PdfOcrRequest& request,
                   Logger* log, PdfOcrText* out);

// Cache directory: `configured`, or <temp>/docucraft-ocr when empty and the
// temp directory exists (desktop); empty when neither is usable.
std::filesystem::path pdfOcrCacheDir(const std::string& configured);

// Cache key of a source file: Options::sourceIdentity when the frontend sent
// one (the plugin's path|mtime|size), else path|mtime|size from the file.
std::string pdfSourceIdentity(const std::filesystem::path& input, const std::string& sourceIdentity);

// True when a cache file for `identity` exists (reflow uses it unasked).
bool pdfOcrCacheExists(const std::filesystem::path& cacheDir, const std::string& identity);

int stextVisibleChars(const fz_stext_page* page);

// Appends the OCR lines as text blocks. replaceText removes the page's own
// text first (Options::pdfIgnoreText); dropCoveredImages unlinks image
// blocks whose area is mostly OCR text (page tiles of a printed web page),
// keeping photos and figures.
void addOcrToStext(fz_context* ctx, fz_stext_page* page, const PdfOcrPage& ocr,
                   bool replaceText, bool dropCoveredImages);

// A scanned page with a text layer of its own (an earlier OCR, or a
// docucraft page-image PDF) whose page picture is split into several
// images: tiles, strips, the two leaves of a landscape spread. The page
// counts as scanned when images together cover most of it, or when the text
// is mostly invisible (render mode 3) and lies on the images. Then an image
// holding a large share of the page's text is the page itself and goes, and
// a smaller one goes when its ink lies inside the text lines or it is blank;
// photos and figures stay. invisibleShare: invisible / all drawn characters.
// Returns the number of images removed (0 on any other page).
int dropScanPageImages(fz_context* ctx, fz_stext_page* page, float invisibleShare);

}  // namespace docucraft

#endif
