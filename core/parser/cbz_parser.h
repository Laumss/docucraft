#ifndef DOCUCRAFT_PARSER_CBZ_PARSER_H_
#define DOCUCRAFT_PARSER_CBZ_PARSER_H_

#include <filesystem>

#include "../comic.h"
#include "../logger.h"

namespace docucraft {

// Parse a CBZ (or plain ZIP) containing images into a ComicDocument.
// Images are sorted by filename and extracted in reading order.
bool parseCbz(const std::filesystem::path& path, ComicDocument* doc, Logger* log,
              bool allowEmpty = false);

}  // namespace docucraft

#endif
