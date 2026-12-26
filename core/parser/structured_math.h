#pragma once

#include <string>

namespace pugi { class xml_node; }

namespace docucraft {
// Prefer author-supplied TeX. Otherwise serialize the presentation tree
// with explicit grouping, without appending duplicate accessibility text.
std::string structuredMath(const pugi::xml_node& root);
}
