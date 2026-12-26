#ifndef DOCUCRAFT_PARSER_BILINGUAL_PARSER_H_
#define DOCUCRAFT_PARSER_BILINGUAL_PARSER_H_

#include <filesystem>
#include <string>

#include "../document.h"
#include "../logger.h"

namespace docucraft {

// Reads "<name>.bilingual.json" (DocuCraft translation job output) into
// paired blocks for the side-by-side layout: every text block becomes a
// source Block (pairSide 0) followed by its translation (pairSide 1) with
// the same pairId; code, math, images, rules and page breaks stay single
// full-width blocks; tables keep the translation in Block::rowsDst.
// Image paths are relative to the JSON file. Block::sourceSpineIndex holds
// the JSON block index, and outline[].block maps to importedOutline through
// it.
bool parseBilingual(const std::filesystem::path& path, Document* out, Logger* log);

// Same, from JSON text; `baseDir` resolves image paths.
bool parseBilingualText(const std::string& json, const std::filesystem::path& baseDir,
                        Document* out, Logger* log);

}  // namespace docucraft

#endif
