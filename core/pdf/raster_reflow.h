#pragma once
#include "../pipeline.h"
#include <cstddef>
#include <vector>

namespace docucraft {
struct Bitmap8;
ink_status_t runPdfRasterReflow(const std::filesystem::path& input,
    const std::filesystem::path& output, const Options& opts,
    const char* jobId, ink_progress_cb progress, void* user, Logger* log,
    std::size_t regionCachePixels = 16u * 1024 * 1024);

ink_status_t renderPdfRasterPages(const std::filesystem::path& input, const Options& opts,
    const char* jobId, Logger* log, std::vector<Bitmap8>* pages);

bool pdfSourceMostlyLandscape(const std::filesystem::path& input, Logger* log);
}
