#ifndef DOCUCRAFT_PARSER_MOBI_PARSER_H_
#define DOCUCRAFT_PARSER_MOBI_PARSER_H_

#include <filesystem>

#include "docucraft/api.h"
#include "../comic.h"
#include "../logger.h"

namespace docucraft {

ink_status_t parseMobi(const std::filesystem::path& path, ComicDocument* doc, Logger* log,
                       bool allowEmpty = false);

}

#endif
