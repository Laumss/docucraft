#pragma once

#include <docucraft/api.h>

namespace docucraft {

using PreviewTrace = void (*)(const char* jobId, const char* event);

ink_status_t previewOutline(const char* input, const char* optionsJson, const char* jobId,
                            char** outJson, PreviewTrace trace = nullptr);
ink_status_t previewPage(const char* input, const char* optionsJson, const char* jobId,
                         int unit, int pageIndex, int width, int height,
                         uint8_t* gray, size_t stride, int* pageCount, PreviewTrace trace = nullptr,
                         int* fittedSize = nullptr);

}
