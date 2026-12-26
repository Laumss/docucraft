#pragma once

#include <docucraft/api.h>

namespace docucraft {

// Per-call, synchronous diagnostics. No callbacks or document data are kept in the cache.
// The public ink_preview_* API leaves trace null.
using PreviewTrace = void (*)(const char* jobId, const char* event);

ink_status_t previewOutline(const char* input, const char* optionsJson, const char* jobId,
                            char** outJson, PreviewTrace trace = nullptr);
// fittedSize receives the actual sheet dimensions within the centered buffer,
// excluding only the scaling padding, never intentional page margins.
ink_status_t previewPage(const char* input, const char* optionsJson, const char* jobId,
                         int unit, int pageIndex, int width, int height,
                         uint8_t* gray, size_t stride, int* pageCount, PreviewTrace trace = nullptr,
                         int* fittedSize = nullptr);

}  // namespace docucraft
