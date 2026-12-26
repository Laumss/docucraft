#ifndef DOCUCRAFT_PARSER_EPUB_FOOTNOTES_H_
#define DOCUCRAFT_PARSER_EPUB_FOOTNOTES_H_

#include <cstddef>
#include <string>

namespace pugi {
class xml_document;
}

namespace docucraft {

struct EpubFootnoteStats {
    int moved = 0;       // notes placed after the paragraph that cites them
    int unresolved = 0;  // references whose note is not in this file
    int orphans = 0;     // notes no reference points at; they stay in place
};

// Reading systems hide epub:type="footnote" elements and show them as popups
// when the noteref link is tapped, so books put them anywhere, often before
// the paragraph citing them. A page has no popups. This moves each note right
// after the paragraph holding its first reference, set smaller and indented,
// and replaces an icon-only reference with a superscript number ([1], counted
// per file). References with their own text keep it. Unresolved references
// and orphan notes are left as they are.
void moveEpubFootnotes(pugi::xml_document& doc, EpubFootnoteStats* stats);

// The same on serialized XHTML. Returns true and fills `out` when a note
// moved; everything else, entities and whitespace included, stays as written.
// False when no note moved or the file is not well-formed XML.
bool rewriteEpubFootnotes(const char* xhtml, size_t len, std::string* out,
                          EpubFootnoteStats* stats);

}  // namespace docucraft

#endif  // DOCUCRAFT_PARSER_EPUB_FOOTNOTES_H_
