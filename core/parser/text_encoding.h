#ifndef DOCUCRAFT_PARSER_TEXT_ENCODING_H_
#define DOCUCRAFT_PARSER_TEXT_ENCODING_H_

#include <string>

namespace docucraft {

std::string decodeTextToUtf8(const std::string& bytes,
                             std::string* encodingName = nullptr);

}

#endif
