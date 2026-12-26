#pragma once

#include <string>

namespace cli {
struct Args;
std::string lower(std::string text);
void resolveFonts(Args& args);
std::string fontFile(const std::string& family, bool allowMemory = false);
int listFonts(const std::string& filter, bool gdi);
}  // namespace cli
