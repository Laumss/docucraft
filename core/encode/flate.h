#ifndef DOCUCRAFT_ENCODE_FLATE_H_
#define DOCUCRAFT_ENCODE_FLATE_H_

#include <cstdint>
#include <vector>

#include "../render/page_raster.h"

namespace docucraft {

// Encode an 8-bit grayscale framebuffer as a PDF FlateDecode image stream
// with 4 bits per sample (16 grey levels, nearest level, no dithering, rows
// byte-aligned, high nibble = left pixel). Returns false when no deflate
// implementation is linked (non-PDFIN builds); callers then fall back to JPEG.
bool encodeFlateGray4(const Bitmap8& src, std::vector<uint8_t>* out);

// "libdeflate", "mupdf-zlib" or "none" — which deflate the build carries.
const char* flateBackendName();

}  // namespace docucraft

#endif
