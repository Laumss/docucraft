#ifndef DOCUCRAFT_ENCODE_JPEG_LIBJPEG_H_
#define DOCUCRAFT_ENCODE_JPEG_LIBJPEG_H_

#include <cstdint>
#include <vector>

namespace docucraft {
namespace detail {

// Baseline grayscale JPEG via the libjpeg bundled in libmupdf-third (PDFIN
// builds only, see jpeg_libjpeg.cpp). Returns false on any libjpeg error.
bool encodeGrayBaseline(const uint8_t* pixels, int width, int height, int stride,
                        int quality, std::vector<uint8_t>* out);

}  // namespace detail
}  // namespace docucraft

#endif
