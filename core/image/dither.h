#ifndef DOCUCRAFT_IMAGE_DITHER_H_
#define DOCUCRAFT_IMAGE_DITHER_H_

#include "../render/page_raster.h"

namespace docucraft {

enum class DitherAlgo { None, Bayer, FloydSteinberg };

// Apply dithering to a grayscale Bitmap8, quantizing to `levels` evenly
// spaced values (default 16, matching e-ink hardware).
// Modifies `bm` in place.
void ditherBayer(Bitmap8* bm, int levels = 16);
void ditherFloydSteinberg(Bitmap8* bm, int levels = 16);

}  // namespace docucraft

#endif
