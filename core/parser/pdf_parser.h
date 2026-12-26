#ifndef DOCUCRAFT_PARSER_PDF_PARSER_H_
#define DOCUCRAFT_PARSER_PDF_PARSER_H_

#include <filesystem>

#include "../document.h"
#include "../logger.h"
#include "../ocr/pdf_ocr.h"

namespace docucraft {

// Re-flow input PDF into DocuCraft Document blocks. Requires the source PDF
// to have a text layer (born-digital or OCR'd). Image-only PDFs would need
// OCR — out of scope for M7.
// Also accepts reflowable documents MuPDF opens (EPUB, FB2, XHTML): they are
// laid out on 600x800pt pages first, then parsed like a PDF (ink_extract).
// `ocr` (ocr/pdf_ocr.h) stands in for the text layer of pages that have
// none; with ignoreText it replaces the text of every page it covers. Image
// blocks that are mostly OCR text (page tiles) are dropped.
// onlyPage >= 0 extracts that source page alone (previews); the body font
// size and running headers use the page and up to two neighbours per side.
bool parsePdf(const std::filesystem::path& path, Document* out, Logger* log,
              const PdfOcrText* ocr = nullptr, bool ignoreText = false, int onlyPage = -1);

}  // namespace docucraft

#endif
