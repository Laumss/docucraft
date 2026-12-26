#ifndef DOCUCRAFT_RENDER_PAGE_RASTER_H_
#define DOCUCRAFT_RENDER_PAGE_RASTER_H_

#include <cstdint>
#include <vector>

#include "../document.h"
#include "../layout/font_set.h"
#include "../layout/line_box.h"
#include "../logger.h"
#include "../options.h"
#include "contrast_lut.h"
#include "font_face.h"

namespace docucraft {

// 8-bit grayscale framebuffer; 0=black, 255=white.
struct Bitmap8 {
    int width  = 0;
    int height = 0;
    std::vector<uint8_t> pixels;     // row-major, stride = width

    void clearWhite() {
        std::fill(pixels.begin(), pixels.end(), uint8_t(255));
    }
};

void drawNoteDivider(Bitmap8* bitmap, NoteRegion region);

// Time spent inside PageRaster::render per stage, microseconds, accumulated
// over every call while the pointer is set. Used by the legacy render timing
// log to say where a slow device spends its page time.
struct RasterStageUs {
    uint64_t clear  = 0;   // framebuffer fill (+ background copy)
    uint64_t decor  = 0;   // ruling, block rects, horizontal rules
    uint64_t glyphs = 0;   // glyph cache lookups + blits (FreeType misses included)
    uint64_t images = 0;   // decode + bilinear scale of placed images
    uint64_t tone   = 0;   // footer + contrast LUT
    uint64_t stroke = 0;   // stroke expand + night invert
};

class PageRaster {
public:
    PageRaster(const Options& opts, const FontSet& fonts, Logger* log);

    // Optional stage timing sink; nullptr (default) measures nothing.
    void setStageStats(RasterStageUs* stats) { stats_ = stats; }

    // totalPages: final pagination count (LayoutResult.pages.size()), used by
    // the reader-style footer (progress bar + "N / Total" / "P%"). 0 disables.
    // shiftLeftPx: for right leaves in book spread, shifts content+images left
    // before background/footer/night-invert so outer margin sits on the right.
    // pageNumberOverride: >0 overrides page.pageNumber for footer display
    // (used by chapter-sliced previews with estimated book page numbers).
    bool render(const PageGlyphs& page, Bitmap8* out,
                const std::vector<ImageData>* images = nullptr,
                int totalPages = 0,
                int shiftLeftPx = 0,
                int pageNumberOverride = 0);

private:
    // Decodes + grayscales + cover-scales opts_.backgroundPath exactly once;
    // every page then reuses the cached page-sized bitmap. nullptr = white.
    const Bitmap8* background();

    const Options& opts_;
    FontSet   fonts_;
    Logger*   log_;
    RasterStageUs* stats_ = nullptr;
    bool      bgTried_ = false;
    bool      bgReady_ = false;
    Bitmap8   bg_;
};

// Morphological dilate on the dark ink channel. Night mode inverts after this,
// so expansion always happens on black-on-white pixels.
void applyStrokeExpand(Bitmap8& bm, double strokeExpand, bool lightInk = false);

// Shifts an 8-bit leaf bitmap left by dx pixels (vacated right columns filled
// with white), shifting imageRects to match and optionally restoring the
// horizontal note-preset divider across the vacated strip.
void shiftBitmapLeftForSpread(Bitmap8& bm, int dx,
                              std::vector<ImageRect>* imageRects = nullptr,
                              bool restoreNoteDivider = false);

// ── Reader-style footer & page background helpers ─────────────────────────
// Shared by PageRaster (legacy text layout) and the MuPDF EPUB pipeline so
// both honor Options.footerProgress / Options.backgroundPath identically.

// Formats the language-independent footer labels ("N / Total" and "P%").
void formatFooterLabels(int pageNumber, int totalPages,
                        std::string* left, std::string* right);

// One pre-rendered footer string ("N / Total" / "P%"). Rendering touches
// FreeType — do it on the thread that owns the faces; blitting is pure
// pixel work and safe on render workers.
struct FooterStrip {
    std::vector<FontFace::Glyph> glyphs;    // in draw order
    int width = 0;
    int inkLeft = 0;
    int inkRight = 0;
    int capHeight = 0;
};

FooterStrip renderFooterStrip(const std::string& utf8, double fontPx,
                              bool embolden, FontFace* regular,
                              FontFace* fallback,
                              bool compactPercent = false);

// Draws the thin progress bar and blits both strips into the fixed bottom
// chrome band after body tone/stroke/background passes and before night invert.
void drawFooterStrips(Bitmap8& bm, const Options& opts,
                      const FooterStrip& left, const FooterStrip& right,
                      int pageNumber, int totalPages);

// Single-threaded convenience: format, render both strips, and draw them.
void drawFooterProgress(Bitmap8& bm, const Options& opts, FontFace* regular,
                        FontFace* fallback, int pageNumber, int totalPages);

// Decodes + grayscales + cover-scales opts.backgroundPath to the full page.
// Returns false (caller keeps a white background) when unset or unreadable.
// Callers draw the page on white and add this with compositePageBackground
// after the tone curve and stroke expansion.
bool loadPageBackground(const Options& opts, Logger* log, Bitmap8* out);

}  // namespace docucraft

#endif
