#ifndef DOCUCRAFT_PARSER_DOCX_PARSER_H_
#define DOCUCRAFT_PARSER_DOCX_PARSER_H_

#include <filesystem>

#include "docucraft/api.h"
#include "../document.h"
#include "../logger.h"

namespace docucraft {

ink_status_t parseDocx(const std::filesystem::path& path, Document* out, Logger* log = nullptr);

}  // namespace docucraft

#endif
