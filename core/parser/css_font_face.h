#ifndef DOCUCRAFT_PARSER_CSS_FONT_FACE_H_
#define DOCUCRAFT_PARSER_CSS_FONT_FACE_H_

// @font-face collector for EPUB stylesheets.
//
// Extracts every @font-face block's family name, src url()/local() entries
// and weight, so callers can decide per family:
//   - resolvable url() → the book embeds the font; leave it alone
//     (embedded fonts always win over user-configured ones)
//   - only local()/dead urls → substitute a user font of the same genre;
//     the local() names double as genre hints (see font_alias.h)
//
// Also handles the sloppy-book case (fonts in the zip but no @font-face at
// all, family referenced bare) via fileStemKey() matching.

#include <string>
#include <vector>

#include "font_alias.h"

namespace docucraft {

struct FontFaceDecl {
    std::string family;                   // as written, unquoted/trimmed
    std::vector<std::string> urls;        // src: url(...) entries, as written
    std::vector<std::string> localNames;  // src: local(...) entries, unquoted
    bool bold = false;                    // font-weight: bold / >= 600
    bool italic = false;                  // font-style: italic / oblique
};

// Scan one stylesheet for @font-face blocks and append declarations.
// Non-@font-face content is ignored (the CssSheet subset parser handles it).
void collectFontFaces(const std::string& css, std::vector<FontFaceDecl>* out);

// Normalized key for matching a family name against a font file name:
// "Fonts/Futura%20Lt.ttf" → "futuralt". Decodes %XX, drops the directory,
// the extension and space/-/_ characters, lowercases ASCII.
std::string fileStemKey(const std::string& zipEntryName);

}  // namespace docucraft

#endif  // DOCUCRAFT_PARSER_CSS_FONT_FACE_H_
