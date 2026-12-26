#ifndef DOCUCRAFT_RENDER_PDF_BITMAP_PROCESSOR_H_
#define DOCUCRAFT_RENDER_PDF_BITMAP_PROCESSOR_H_

#include <vector>

#include "contrast_lut.h"
#include "page_raster.h"

namespace docucraft {

// Post-processes a PDF raster page only. EPUB/Markdown use their existing
// contrast path. Operations are deliberately grayscale and deterministic.
// Ink density levels 10..16 (pdfContrast 2.0..2.6): text and lines go
// to pure black, and pages without pictures are stored losslessly so that JPEG
// does not lift them again (pdf/raster_reflow.cpp).
inline bool pdfForcesPureBlack(double contrast) { return contrast >= 1.995; }

struct PdfBitmapOptions {
    bool trim = true;
    int watermarkThreshold = 0; // 0 disables conservative watermark removal
    double gamma = 1.0;
    double contrast = 1.0;
    // Graded 3x3 ink expansion after the tone curve; 0.00..0.10 like
    // Options::strokeExpand (0.10 = one full expansion, +1px per side).
    double strokeExpand = 0.0;
    // Tone of raster pictures when the page carries a base layer, on the
    // EPUB imageContrastBoost scale (-0.50..1.00 = levels -10..20 of
    // buildImageContrastLut; 0 keeps the picture's own tones).
    double imageContrast = 0.0;
    // Tone of the rest of the base layer (filled boxes, bands, shadings),
    // -1..1: below 0 fades toward white (-1 = no background), above 0
    // darkens with gamma 1 + 2*fillTone (1 = gamma 3), 0 keeps the gray.
    double fillTone = 0.0;
};

// Enhance a scan in-place within its own strip, before page-wide ink tone.
void enhanceScan(uint8_t* pixels, int width, int height, int stride, int clarity, int clean);

// Shared by the raster pipeline and the built-in layered sample.
PdfBitmapOptions pdfBitmapOptions(const Options& opts);

// The fillTone curve, shared with the tests.
void buildFillToneLut(double fillTone, uint8_t (&lut)[256]);

// The same page rendered without its ink: no text, stroked lines, thin
// rules, stencil masks or page scans. What remains is pictures and filled
// backgrounds. With a base layer, gamma/contrast/stroke act on the ink
// relative to the background under it, pictures (`images`, page pixels)
// take imageContrast, and the remaining background takes fillTone.
struct PdfBaseLayer {
    const Bitmap8* pixels = nullptr;   // same size as the page, 255 = paper
    std::vector<ImageRect> images;
};

void processPdfBitmap(Bitmap8* bitmap, const PdfBitmapOptions& options,
                      Logger* log = nullptr,
                      const PdfBaseLayer* base = nullptr);

}  // namespace docucraft

#endif
