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

struct Bitmap8 {
    int width  = 0;
    int height = 0;
    std::vector<uint8_t> pixels;

    void clearWhite() {
        std::fill(pixels.begin(), pixels.end(), uint8_t(255));
    }
};

void drawNoteDivider(Bitmap8* bitmap, NoteRegion region);

struct RasterStageUs {
    uint64_t clear  = 0;
    uint64_t decor  = 0;
    uint64_t glyphs = 0;
    uint64_t images = 0;
    uint64_t tone   = 0;
    uint64_t stroke = 0;
};

class PageRaster {
public:
    PageRaster(const Options& opts, const FontSet& fonts, Logger* log);

    void setStageStats(RasterStageUs* stats) { stats_ = stats; }

    bool render(const PageGlyphs& page, Bitmap8* out,
                const std::vector<ImageData>* images = nullptr,
                int totalPages = 0,
                int shiftLeftPx = 0,
                int pageNumberOverride = 0);

private:
    const Bitmap8* background();

    const Options& opts_;
    FontSet   fonts_;
    Logger*   log_;
    RasterStageUs* stats_ = nullptr;
    bool      bgTried_ = false;
    bool      bgReady_ = false;
    Bitmap8   bg_;
};

void applyStrokeExpand(Bitmap8& bm, double strokeExpand, bool lightInk = false);

void shiftBitmapLeftForSpread(Bitmap8& bm, int dx,
                              std::vector<ImageRect>* imageRects = nullptr,
                              bool restoreNoteDivider = false);

void formatFooterLabels(int pageNumber, int totalPages,
                        std::string* left, std::string* right);

struct FooterStrip {
    std::vector<FontFace::Glyph> glyphs;
    int width = 0;
    int inkLeft = 0;
    int inkRight = 0;
    int capHeight = 0;
};

FooterStrip renderFooterStrip(const std::string& utf8, double fontPx,
                              bool embolden, FontFace* regular,
                              FontFace* fallback,
                              bool compactPercent = false);

void drawFooterStrips(Bitmap8& bm, const Options& opts,
                      const FooterStrip& left, const FooterStrip& right,
                      int pageNumber, int totalPages);

void drawFooterProgress(Bitmap8& bm, const Options& opts, FontFace* regular,
                        FontFace* fallback, int pageNumber, int totalPages);

bool loadPageBackground(const Options& opts, Logger* log, Bitmap8* out);

}

#endif
