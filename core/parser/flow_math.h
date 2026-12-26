#pragma once

#include "document.h"

namespace docucraft {
// Render the supported TeX subset and retain the exact expression for export.
void appendMath(const std::string& tex, std::vector<InlineRun>& runs,
                const std::string& source = {}, const std::string& linkTarget = {});

// Bare alt text only counts when an explicit math role identifies the image.
void identifyMathImage(ImageData& image, bool mathRole = false, std::string tex = {});

// Matches $…$, $$…$$, \(…\) and \[…\] without consuming unmatched delimiters.
size_t mathEnd(const std::string& text, size_t start, size_t* delimiterSize);
void appendDelimitedMath(const std::string& source, size_t delimiterSize,
                         std::vector<InlineRun>& runs, const std::string& linkTarget = {});
}  // namespace docucraft
