#ifndef DOCUCRAFT_PARSER_TEXT_NORMALIZER_H_
#define DOCUCRAFT_PARSER_TEXT_NORMALIZER_H_

#include "../document.h"

namespace docucraft {

void normalizeSourceParagraphIndents(Document* doc);

void normalizeCompactText(Document* doc);

}

#endif
