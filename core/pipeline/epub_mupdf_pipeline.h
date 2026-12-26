#pragma once

#include "pipeline.h"
#include "pipeline/session_cache.h"
#include "render/contrast_lut.h"
#include "render/page_raster.h"

namespace docucraft {

// Ruled lines under the text rows of a MuPDF-rendered page (Options::drawRuling).
void drawMupdfRuling(Bitmap8* bitmap, const std::vector<PlacedGlyph>& glyphs,
                     const Options& opts);

// The tone steps after layout and decorations of a MuPDF-rendered page:
// contrast (pictures with imageLut), stroke, page background, optional footer,
// and night invert.
void finishMupdfPage(Bitmap8* bitmap, const std::vector<ImageRect>& pictures, const Options& opts,
                     const uint8_t (&textLut)[256], const uint8_t (&imageLut)[256], const Bitmap8* background,
                     const FooterStrip* footerLeft = nullptr, const FooterStrip* footerRight = nullptr,
                     int pageNumber = 0, int totalPages = 0);

ink_status_t runEpubMupdfPipeline(const std::filesystem::path& input,
                         const std::filesystem::path& output,
                         const Options& opts, const char* jobId,
                         ink_progress_cb progressCb, void* progressUserdata,
                         Logger* log, ConvertSession& session);

}  // namespace docucraft
