#ifndef DOCUCRAFT_PARSER_TEXT_NORMALIZER_H_
#define DOCUCRAFT_PARSER_TEXT_NORMALIZER_H_

#include "../document.h"

namespace docucraft {

// Remove source line-start spacing from paragraph content before layout adds
// the selected first-line indent. Call this for non-Markdown inputs; Markdown
// indentation has already been consumed as syntax by md_parser.cpp.
void normalizeSourceParagraphIndents(Document* doc);

// Dense/Web preset cleanup, derived from the EmEditor punctuation-normalizing
// and PDF trailing-space macros used by the book-library workflow.
void normalizeCompactText(Document* doc);

}  // namespace docucraft

#endif  // DOCUCRAFT_PARSER_TEXT_NORMALIZER_H_
