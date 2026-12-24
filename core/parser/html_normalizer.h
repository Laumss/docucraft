#pragma once

#include <string>

namespace docucraft {
std::string normalizeHtmlToXhtml(const std::string& rawHtml);
std::string expandHtmlEntities(const std::string& text);
}
