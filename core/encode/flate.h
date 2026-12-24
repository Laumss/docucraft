#ifndef DOCUCRAFT_ENCODE_FLATE_H_
#define DOCUCRAFT_ENCODE_FLATE_H_

#include <cstdint>
#include <vector>

#include "../render/page_raster.h"

namespace docucraft {

bool encodeFlateGray4(const Bitmap8& src, std::vector<uint8_t>* out);

const char* flateBackendName();

}

#endif
