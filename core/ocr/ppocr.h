#ifndef DOCUCRAFT_OCR_PPOCR_H_
#define DOCUCRAFT_OCR_PPOCR_H_

// Text recognition for page images without a usable text layer (PDF raster
// scans, pages collaged from screenshots). PP-OCRv5 mobile detection and
// recognition models run on ncnn; both are embedded in the library
// (ocr/ppocr_models.cpp), so frontends pass no model paths.
//
// Built only when third_party/ncnn has a library for the target
// (DOCUCRAFT_HAS_OCR); otherwise PpOcr::create returns nullptr.

#include <functional>
#include <memory>
#include <string>
#include <vector>

#include "render/contrast_lut.h"
#include "render/page_raster.h"

namespace docucraft {

struct Logger;

struct OcrGlyph {
    std::string text;    // UTF-8, one character (" " for spaces)
    float x0 = 0, x1 = 0;
};

// One recognized line in page pixels: baseline y, font size from the line's
// ink height, characters left to right with their x spans.
struct OcrTextLine {
    float baseline = 0;
    float fontPx = 0;
    std::vector<OcrGlyph> glyphs;
};

struct OcrStats {
    int lines = 0;
    int chars = 0;
    long long detectMs = 0;
    long long recognizeMs = 0;
};

class PpOcr {
public:
    // Loads both networks once; detection runs on `threads` ncnn threads.
    // nullptr when OCR is not built in or the models fail to load (logged).
    static std::shared_ptr<PpOcr> create(Logger* log, int threads);
    ~PpOcr();

    // Recognizes horizontal text inside `region` of a gray page (255 = paper)
    // and appends its lines in reading order. Character x spans come from
    // the recognizer's time steps. Thread-safe; `threads` lines are
    // recognized at once.
    // Returns false on cancellation and leaves the caller's output untouched.
    // Progress runs before each group of four lines, starting at detection.
    bool recognize(const Bitmap8& page, const ImageRect& region, int threads,
                   std::vector<OcrTextLine>* out, OcrStats* stats,
                   const std::function<void(int)>& lineProgress = {}) const;

private:
    PpOcr();
    struct Impl;
    std::unique_ptr<Impl> impl_;
};

bool ocrAvailable();

}  // namespace docucraft

#endif
