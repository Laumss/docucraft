#ifndef DOCUCRAFT_PARSER_TEXT_ENCODING_H_
#define DOCUCRAFT_PARSER_TEXT_ENCODING_H_

#include <string>

namespace docucraft {

// Converts the raw bytes of a plain-text file (TXT/Markdown) to UTF-8.
//
// Order: BOM (UTF-8 / UTF-16LE / UTF-16BE) → BOM-less UTF-16 (zero-byte
// pattern) → valid UTF-8 → GB18030 and Big5 (PDFIN builds, MuPDF's CJK
// text decoder; whichever yields fewer replacement characters) → bytes as-is.
// `encodingName`, when non-null, receives the detected encoding.
std::string decodeTextToUtf8(const std::string& bytes,
                             std::string* encodingName = nullptr);

}  // namespace docucraft

#endif  // DOCUCRAFT_PARSER_TEXT_ENCODING_H_
