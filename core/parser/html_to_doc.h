#pragma once

#include <functional>
#include "document.h"
#include "logger.h"

namespace pugi { class xml_node; }

namespace docucraft {
class CssSheet;
struct EpubFootnoteStats;

// Each container resolves image and stylesheet URLs relative to this chapter.
struct HtmlToDocContext {
    std::string path;
    int spineIndex = -1;
    Logger* log = nullptr;
    const CssSheet* styles = nullptr;
    EpubFootnoteStats* footnotes = nullptr;
    std::function<bool(const std::string&, std::vector<uint8_t>*)> readImage;
    std::function<bool(const std::string&, std::string*)> readCss;
    std::function<void(const std::string&, const std::string&)> registerFonts;
    bool useBodyPageMargins = true;
    bool deferImages = false;  // readImage records the reference without filling the buffer.
};

void appendHtmlToDocument(const std::string& xhtml, const HtmlToDocContext& ctx, Document* doc);

namespace html {
std::string trim(const std::string& s);
bool nameEq(const pugi::xml_node& node, const char* name);
std::string collapseWhitespaceText(const std::string& text);
}
}  // namespace docucraft
