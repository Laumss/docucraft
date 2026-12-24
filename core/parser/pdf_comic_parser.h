#ifndef DOCUCRAFT_PARSER_PDF_COMIC_PARSER_H_
#define DOCUCRAFT_PARSER_PDF_COMIC_PARSER_H_

#include <filesystem>

#include "../comic.h"
#include "../logger.h"

namespace docucraft {

bool parsePdfComic(const std::filesystem::path& path, ComicDocument* doc,
                   Logger* log, bool allowEmpty = false, bool indexOnly = false);

bool readPdfComicImage(const std::filesystem::path& path, const ComicPage& ref,
                       std::vector<uint8_t>* data);

}

#endif
