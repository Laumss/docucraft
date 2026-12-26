#ifndef DOCUCRAFT_PARSER_FONT_ALIAS_H_
#define DOCUCRAFT_PARSER_FONT_ALIAS_H_

// Family-name → semantic role mapping for CJK EPUB typography.
//
// Chinese/Japanese EPUBs reference fonts by a small set of semantic genres —
// 宋体/明朝 (serif), 黑体/ゴシック (sans), 楷体/仿宋 (kai, used for quotes) —
// under dozens of concrete family names ("STKaiTi", "DK-SONGTI", "楷体_GB2312",
// publisher aliases like "fzlth"). This table normalizes any such name to one
// of four roles so the pipeline can substitute a user-configured font of the
// matching genre when the book does not embed the real font.
//
// `@font-face { font-family:X; src:local("微软雅黑"),local("黑体") }` is the
// other signal: the local() names describe the *intent* of an otherwise opaque
// family name. roleFromNames() walks a name list and returns the first hit.

#include <cstdint>
#include <string>
#include <vector>

namespace docucraft {

enum class FontRole : int8_t {
    None  = -1,   // unknown family — leave the engine's default behavior
    Serif = 0,    // 宋体/明朝/serif — maps to the user's regular font
    Sans  = 1,    // 黑体/ゴシック/sans-serif
    Kai   = 2,    // 楷体/仿宋 — quotes, annotations
    Mono  = 3,    // code
};

// Normalize a family name for table lookup: strip quotes, whitespace,
// '-'/'_', lowercase ASCII. CJK bytes pass through untouched.
std::string normalizeFamilyKey(const std::string& family);

// Role for a single family name (normalized internally). FontRole::None when
// the name is unknown or a no-op keyword (normal/inherit/initial).
FontRole roleForFamily(const std::string& family);

// First recognizable role in an ordered name list (a CSS font-family stack or
// the local() names of an @font-face). FontRole::None when nothing matches.
FontRole roleFromNames(const std::vector<std::string>& names);

// Split a CSS font-family value ("'Futura Lt', \"Normal\", serif") into
// trimmed, unquoted names. Empty entries are dropped.
std::vector<std::string> splitFamilyList(const std::string& value);

}  // namespace docucraft

#endif  // DOCUCRAFT_PARSER_FONT_ALIAS_H_
