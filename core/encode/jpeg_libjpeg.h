#ifndef DOCUCRAFT_ENCODE_JPEG_LIBJPEG_H_
#define DOCUCRAFT_ENCODE_JPEG_LIBJPEG_H_

#include <cstdint>
#include <vector>

namespace docucraft {
namespace detail {

bool encodeGrayBaseline(const uint8_t* pixels, int width, int height, int stride,
                        int quality, std::vector<uint8_t>* out);

}
}

#endif
