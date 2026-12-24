#ifndef DOCUCRAFT_PARSER_EPUB_FOOTNOTES_H_
#define DOCUCRAFT_PARSER_EPUB_FOOTNOTES_H_

#include <cstddef>
#include <string>

namespace pugi {
class xml_document;
}

namespace docucraft {

struct EpubFootnoteStats {
    int moved = 0;
    int unresolved = 0;
    int orphans = 0;
};

void moveEpubFootnotes(pugi::xml_document& doc, EpubFootnoteStats* stats);

bool rewriteEpubFootnotes(const char* xhtml, size_t len, std::string* out,
                          EpubFootnoteStats* stats);

}

#endif
