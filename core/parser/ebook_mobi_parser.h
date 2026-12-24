#pragma once

#include <filesystem>
#include "docucraft/api.h"
#include "document.h"
#include "logger.h"

namespace docucraft {
bool isMobiComicBook(const std::filesystem::path& path, ink_status_t* status = nullptr);
ink_status_t parseEbookMobi(const std::filesystem::path& path, Document* out, Logger* log = nullptr);
}
