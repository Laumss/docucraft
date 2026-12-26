#ifndef DOCUCRAFT_UTIL_TEXT_JOIN_H_
#define DOCUCRAFT_UTIL_TEXT_JOIN_H_

// Soft-wrap joining rules for CJK text.
//
// A hard-wrapped source line that continues the same paragraph must be glued
// to the previous line. Latin scripts need a space at the seam ("hello" +
// "world" → "hello world"); CJK does not, and inserting one produces a visible
// gap at every wrap point — very obvious in vertical layout. These helpers
// decide per-seam by looking at the codepoints on either side.

#include <cstddef>
#include <cstdint>
#include <string>

namespace docucraft {
namespace textjoin {

// Decode the UTF-8 codepoint starting at `i`. Returns 0 on malformed input.
inline uint32_t decodeAt(const std::string& s, size_t i) {
    if (i >= s.size()) return 0;
    const uint8_t* p = (const uint8_t*)s.data();
    size_t n = s.size();
    uint8_t c = p[i];
    if (c < 0x80) return c;
    if ((c & 0xE0) == 0xC0 && i + 1 < n)
        return ((uint32_t)(c & 0x1F) << 6) | (p[i + 1] & 0x3F);
    if ((c & 0xF0) == 0xE0 && i + 2 < n)
        return ((uint32_t)(c & 0x0F) << 12) | ((uint32_t)(p[i + 1] & 0x3F) << 6)
             | (p[i + 2] & 0x3F);
    if ((c & 0xF8) == 0xF0 && i + 3 < n)
        return ((uint32_t)(c & 0x07) << 18) | ((uint32_t)(p[i + 1] & 0x3F) << 12)
             | ((uint32_t)(p[i + 2] & 0x3F) << 6) | (p[i + 3] & 0x3F);
    return 0;
}

// First codepoint of `s` (0 if empty/malformed).
inline uint32_t firstCodepoint(const std::string& s) { return decodeAt(s, 0); }

// Last codepoint of `s` (0 if empty/malformed). Walks back over continuation
// bytes (0b10xxxxxx) to find the start of the final sequence.
inline uint32_t lastCodepoint(const std::string& s) {
    if (s.empty()) return 0;
    const uint8_t* p = (const uint8_t*)s.data();
    size_t i = s.size() - 1;
    size_t guard = 0;
    while (i > 0 && (p[i] & 0xC0) == 0x80 && guard < 3) { --i; ++guard; }
    return decodeAt(s, i);
}

// Scripts that are written without inter-word spaces. A seam touching one of
// these on either side must not get a space.
inline bool isWideScript(uint32_t cp) {
    return (cp >= 0x1100  && cp <= 0x11FF)    // Hangul Jamo
        || (cp >= 0x2E80  && cp <= 0x303F)    // CJK radicals, Kangxi, CJK punct
        || (cp >= 0x3040  && cp <= 0x30FF)    // Hiragana, Katakana
        || (cp >= 0x3100  && cp <= 0x312F)    // Bopomofo
        || (cp >= 0x3130  && cp <= 0x318F)    // Hangul compatibility Jamo
        || (cp >= 0x31A0  && cp <= 0x31BF)    // Bopomofo extended
        || (cp >= 0x31F0  && cp <= 0x31FF)    // Katakana phonetic extensions
        || (cp >= 0x3400  && cp <= 0x4DBF)    // CJK Unified Ext A
        || (cp >= 0x4E00  && cp <= 0x9FFF)    // CJK Unified
        || (cp >= 0xA000  && cp <= 0xA4CF)    // Yi
        || (cp >= 0xAC00  && cp <= 0xD7AF)    // Hangul syllables
        || (cp >= 0xF900  && cp <= 0xFAFF)    // CJK compatibility ideographs
        || (cp >= 0xFE10  && cp <= 0xFE1F)    // Vertical forms
        || (cp >= 0xFE30  && cp <= 0xFE4F)    // CJK compatibility forms
        || (cp >= 0xFF00  && cp <= 0xFF60)    // Fullwidth forms
        || (cp >= 0xFFE0  && cp <= 0xFFE6)    // Fullwidth signs
        || (cp >= 0x20000 && cp <= 0x2FA1F);  // CJK Unified Ext B..F + compat
}

// True when joining `prev` and `next` across a soft wrap needs a space.
// Only Latin-ish seams do; anything touching a wide script does not.
inline bool needsSpace(const std::string& prev, const std::string& next) {
    if (prev.empty() || next.empty()) return false;
    uint32_t a = lastCodepoint(prev);
    uint32_t b = firstCodepoint(next);
    if (a == 0 || b == 0) return false;
    // Already spaced on either side.
    if (a == ' ' || a == '\t' || b == ' ' || b == '\t') return false;
    if (isWideScript(a) || isWideScript(b)) return false;
    // Dashes, curly quotes and ellipsis (U+2010..U+2027) are CJK punctuation
    // as often as Latin: only space them when the other side is a letter or
    // digit ("……" + "“你好" stays tight, "said—" + "and" gets the space).
    auto isAsciiAlnum = [](uint32_t c) {
        return (c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
    };
    const bool aPunct = a >= 0x2010 && a <= 0x2027;
    const bool bPunct = b >= 0x2010 && b <= 0x2027;
    if (aPunct && !isAsciiAlnum(b)) return false;
    if (bPunct && !isAsciiAlnum(a)) return false;
    // Hyphenated word split across lines: "exam-" + "ple" → "exam-ple".
    if (a == '-' && b >= 'a' && b <= 'z') return false;
    return true;
}

// Append `next` to `buf` as a soft-wrap continuation, inserting a space only
// when the seam calls for one.
inline void appendSoftWrap(std::string& buf, const std::string& next) {
    if (buf.empty()) { buf = next; return; }
    if (needsSpace(buf, next)) buf.push_back(' ');
    buf.append(next);
}

}  // namespace textjoin
}  // namespace docucraft

#endif  // DOCUCRAFT_UTIL_TEXT_JOIN_H_
