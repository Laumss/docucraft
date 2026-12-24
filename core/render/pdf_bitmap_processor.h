#ifndef DOCUCRAFT_RENDER_PDF_BITMAP_PROCESSOR_H_
#define DOCUCRAFT_RENDER_PDF_BITMAP_PROCESSOR_H_

#include <vector>

#include "contrast_lut.h"
#include "page_raster.h"

namespace docucraft {

inline bool pdfForcesPureBlack(double contrast) { return contrast >= 1.995; }

struct PdfBitmapOptions {
    bool trim = true;
    int watermarkThreshold = 0;
    double gamma = 1.0;
    double contrast = 1.0;
    double strokeExpand = 0.0;
    double imageContrast = 0.0;
    double fillTone = 0.0;
};

void enhanceScan(uint8_t* pixels, int width, int height, int stride, int clarity, int clean);

PdfBitmapOptions pdfBitmapOptions(const Options& opts);

void buildFillToneLut(double fillTone, uint8_t (&lut)[256]);

struct PdfBaseLayer {
    const Bitmap8* pixels = nullptr;
    std::vector<ImageRect> images;
};

void processPdfBitmap(Bitmap8* bitmap, const PdfBitmapOptions& options,
                      Logger* log = nullptr,
                      const PdfBaseLayer* base = nullptr);

}

#endif
