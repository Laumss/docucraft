#ifndef DOCUCRAFT_PARSER_MOBI_PARSER_H_
#define DOCUCRAFT_PARSER_MOBI_PARSER_H_

#include <filesystem>

#include "docucraft/api.h"
#include "../comic.h"
#include "../logger.h"

namespace docucraft {

// Extract embedded images from a MOBI/PRC or KF8 file.
// Scans PDB records for JPEG/PNG/GIF/BMP magic bytes.
ink_status_t parseMobi(const std::filesystem::path& path, ComicDocument* doc, Logger* log,
                       bool allowEmpty = false);

}  // namespace docucraft

#endif
