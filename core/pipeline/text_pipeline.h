#pragma once

#include "pipeline.h"
#include "pipeline/session_cache.h"
#include "document.h"
#include "ocr/pdf_ocr.h"

namespace docucraft {

struct EpubPreview;

ink_status_t runTextPipeline(const std::filesystem::path& input,
                         const std::filesystem::path& output,
                         const Options& opts, const char* jobId,
                         ink_progress_cb progressCb, void* progressUserdata,
                         Logger* log, ConvertSession& session);

ink_status_t parseInput(const std::filesystem::path& in, Document* doc,
                const Options& opts, Logger* log, const PdfOcrText* pdfOcr = nullptr,
                EpubPreview* epubPreview = nullptr);
bool loadPdfOcrForParse(const std::filesystem::path& input, const Options& useOpts,
                        const char* jobId, ink_progress_cb progressCb, void* progressUserdata,
                        Logger* log, PdfOcrText* out, std::string* ocrKey);

void prepareTextOptions(Options& opts, Logger* log);
// Adds the document's CSS body margins (EPUB) to the page margins; false
// when it has none.
bool applyCssPageMargins(const Document& doc, Options* opts);
using FontBytes = std::shared_ptr<const std::vector<uint8_t>>;
struct LoadedFontBytes {
    FontBytes regular, bold, mono, sans, kai, fallback;
};
LoadedFontBytes loadFontBytes(const Options& o, Logger* log);

}  // namespace docucraft
