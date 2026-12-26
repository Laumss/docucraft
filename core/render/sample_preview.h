#pragma once

#include "docucraft/api.h"

namespace docucraft {
enum class SampleKind { Text, PdfTone, Comic };

ink_status_t renderSample(SampleKind kind, const char* json, const char* locale, int index,
                          int width, int height, uint8_t* gray, size_t stride, int* pageCount);
}  // namespace docucraft
