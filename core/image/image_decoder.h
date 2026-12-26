#ifndef DOCUCRAFT_IMAGE_IMAGE_DECODER_H_
#define DOCUCRAFT_IMAGE_IMAGE_DECODER_H_

#include "../render/page_raster.h"

namespace docucraft {

// Decode raw image bytes (JPEG/PNG/GIF/BMP; WebP when built with libwebp)
// to 8-bit grayscale Bitmap8. WebP alpha is composited over white.
bool decodeToGray(const uint8_t* data, size_t len, Bitmap8* out);

// Decode page artwork over opaque white, preserving PNG/GIF alpha coverage.
bool decodeToGrayOnWhite(const uint8_t* data, size_t len, Bitmap8* out);

// RIFF....WEBP header (readers such as MuPDF cannot show these).
bool isWebpImage(const uint8_t* data, size_t len);

// Query image dimensions without full decode.
bool imageInfo(const uint8_t* data, size_t len, int* width, int* height);

// Scale a Bitmap8 to fit within targetW x targetH, maintaining aspect ratio.
// Result is centered on a white background of exactly targetW x targetH.
void scaleToFit(const Bitmap8& src, int targetW, int targetH, Bitmap8* out);

}  // namespace docucraft

#endif
