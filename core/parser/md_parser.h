#ifndef DOCUCRAFT_PARSER_MD_PARSER_H_
#define DOCUCRAFT_PARSER_MD_PARSER_H_

#include "../document.h"

#include <filesystem>

namespace docucraft {

// CommonMark/GFM subset: headings, fenced code, rules, lists, paragraphs,
// tables, blockquotes, local standalone images, emphasis/strong/code, plus the
// same practical LaTeX subset as Inkling MarkdownView ($...$, $$...$$, symbols,
// scripts, frac/sqrt). Unsupported: reference definitions, remote images, raw
// HTML pass-through, full TeX layout.
bool parseMarkdown(const std::filesystem::path& path, Document* out);
bool parseMarkdownFromString(const std::string& src, Document* out);

}  // namespace docucraft

#endif
