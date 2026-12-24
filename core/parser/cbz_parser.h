#ifndef DOCUCRAFT_PARSER_CBZ_PARSER_H_
#define DOCUCRAFT_PARSER_CBZ_PARSER_H_

#include <filesystem>

#include "../comic.h"
#include "../logger.h"

namespace docucraft {

bool parseCbz(const std::filesystem::path& path, ComicDocument* doc, Logger* log,
              bool allowEmpty = false);

}

#endif
