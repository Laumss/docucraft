#ifndef DOCUCRAFT_PARSER_PDF_PARSER_H_
#define DOCUCRAFT_PARSER_PDF_PARSER_H_

#include <filesystem>

#include "../document.h"
#include "../logger.h"
#include "../ocr/pdf_ocr.h"

namespace docucraft {

bool parsePdf(const std::filesystem::path& path, Document* out, Logger* log,
              const PdfOcrText* ocr = nullptr, bool ignoreText = false, int onlyPage = -1);

}

#endif
