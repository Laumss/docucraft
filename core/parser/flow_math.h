#pragma once

#include "document.h"

namespace docucraft {
void appendMath(const std::string& tex, std::vector<InlineRun>& runs,
                const std::string& source = {}, const std::string& linkTarget = {});

void identifyMathImage(ImageData& image, bool mathRole = false, std::string tex = {});

size_t mathEnd(const std::string& text, size_t start, size_t* delimiterSize);
void appendDelimitedMath(const std::string& source, size_t delimiterSize,
                         std::vector<InlineRun>& runs, const std::string& linkTarget = {});
}
