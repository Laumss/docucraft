#pragma once

#include <string>

namespace pugi { class xml_node; }

namespace docucraft {
std::string structuredMath(const pugi::xml_node& root);
}
