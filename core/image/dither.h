#ifndef DOCUCRAFT_IMAGE_DITHER_H_
#define DOCUCRAFT_IMAGE_DITHER_H_

#include "../render/page_raster.h"

namespace docucraft {

enum class DitherAlgo { None, Bayer, FloydSteinberg };

void ditherBayer(Bitmap8* bm, int levels = 16);
void ditherFloydSteinberg(Bitmap8* bm, int levels = 16);

}

#endif
