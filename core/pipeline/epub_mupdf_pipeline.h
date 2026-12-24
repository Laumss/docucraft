#pragma once

#include "pipeline.h"
#include "pipeline/session_cache.h"
#include "render/contrast_lut.h"
#include "render/page_raster.h"

namespace docucraft {

void drawMupdfRuling(Bitmap8* bitmap, const std::vector<PlacedGlyph>& glyphs,
                     const Options& opts);

void finishMupdfPage(Bitmap8* bitmap, const std::vector<ImageRect>& pictures, const Options& opts,
                     const uint8_t (&textLut)[256], const uint8_t (&imageLut)[256], const Bitmap8* background,
                     const FooterStrip* footerLeft = nullptr, const FooterStrip* footerRight = nullptr,
                     int pageNumber = 0, int totalPages = 0);

ink_status_t runEpubMupdfPipeline(const std::filesystem::path& input,
                         const std::filesystem::path& output,
                         const Options& opts, const char* jobId,
                         ink_progress_cb progressCb, void* progressUserdata,
                         Logger* log, ConvertSession& session);

}
