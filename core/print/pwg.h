#ifndef DOCUCRAFT_PRINT_PWG_H_
#define DOCUCRAFT_PRINT_PWG_H_

#include <cstddef>
#include <cstdint>
#include <vector>

namespace docucraft {
namespace pwg {

// PWG Raster (PWG 5102.4) page data for the Android direct-print path. The
// Kotlin PwgRasterEncoder produced these bytes pixel by pixel in a JVM loop;
// a 600 DPI A4 page is 35 M pixels, so the loop lives here now and the Kotlin
// side keeps its loop only as a fallback. Output is byte-identical.
//
// Pixel formats: unit 1 = Sgray_8 (one byte per pixel), unit 3 = Srgb_8.

// Converts `rows` rows of 32-bit RGBA pixels (R at the lowest address, as
// Android's ANDROID_BITMAP_FORMAT_RGBA_8888 stores them; `srcStride` bytes per
// row) into tightly packed Sgray_8 (color=false) or Srgb_8 (color=true) rows.
// Gray weights match the Kotlin encoder: (77 R + 150 G + 29 B) >> 8.
void convertRgba8888(const uint8_t* src, size_t srcStride, int width, int rows,
                     bool color, std::vector<uint8_t>* dst);

// Appends the PWG line data for `rows` rows of `width` pixels (`unit` bytes
// each, rows packed back to back) to *out: per distinct row one line-repeat
// byte (number of identical following rows, at most 255) followed by the
// PackBits line: 0x00..0x7F = a run of (n+1) copies of the next pixel,
// 0x81..0xFF = (257-n) literal pixels (a single literal pixel is written as
// 0x00 + pixel, like the Kotlin encoder did). Row repeats never cross the
// rows given here, so feeding a page in strips produces valid output; the
// seam merely restarts the run.
void encodeRows(const uint8_t* data, int width, int rows, int unit,
                std::vector<uint8_t>* out);

// Inverse of encodeRows for exactly `rows` rows; false on malformed input.
// *consumed (optional) receives the number of input bytes used.
bool decodeRows(const uint8_t* data, size_t size, int width, int rows, int unit,
                std::vector<uint8_t>* pixels, size_t* consumed = nullptr);

}  // namespace pwg
}  // namespace docucraft

#endif
