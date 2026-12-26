#ifndef DOCUCRAFT_PARSER_TXT_PARSER_H_
#define DOCUCRAFT_PARSER_TXT_PARSER_H_

#include "../document.h"

#include <filesystem>

namespace docucraft {

enum class TxtMode {
    Normal,   // default: blank-line = paragraph separator, soft-wrap merge
    Poetry,   // fresh/poetry: each line is a separate block, strip leading
              // whitespace, 【title】 → Heading
    Web,      // web-novel: collapse consecutive blank lines into one separator
};

bool parseTxt(const std::filesystem::path& path, Document* out,
              TxtMode mode = TxtMode::Normal);
// Chapter-heading level of one trimmed plain-text line (第N章/回/卷, 序章,
// Chapter N …), 0 when it is not a heading. Shared with the EPUB parser for
// books whose chapter titles are bare paragraphs.
int plainTextChapterLevel(const std::string& trimmedLine);

bool parseTxtFromString(const std::string& src, Document* out,
                        TxtMode mode = TxtMode::Normal);

}  // namespace docucraft

#endif
