#pragma once
#include "../pipeline.h"
#include <cstddef>
#include <vector>

namespace docucraft {
struct Bitmap8;
// Shared by CLI, JNI conversion and JNI preview. All dimensions and margins
// are resolved output pixels; source PDF coordinates remain in PDF points.
// The per-layer cache budget is in grayscale pixels. Zero selects strip rendering.
ink_status_t runPdfRasterReflow(const std::filesystem::path& input,
    const std::filesystem::path& output, const Options& opts,
    const char* jobId, ink_progress_cb progress, void* user, Logger* log,
    std::size_t regionCachePixels = 16u * 1024 * 1024);

// Document preview: lays out source page opts.pdfPreviewSourcePage alone and
// returns its output pages as finished bitmaps (filters applied, not
// encoded) instead of writing a PDF. OCR results are only read from the
// conversion cache (pdfOcr); nothing is recognized.
ink_status_t renderPdfRasterPages(const std::filesystem::path& input, const Options& opts,
    const char* jobId, Logger* log, std::vector<Bitmap8>* pages);

// Samples up to 40 pages to determine whether a source PDF is predominantly landscape.
bool pdfSourceMostlyLandscape(const std::filesystem::path& input, Logger* log);
}
