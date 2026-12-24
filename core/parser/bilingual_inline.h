#pragma once

#include "document.h"

namespace docucraft {
std::string encodeBilingualRuns(const std::vector<InlineRun>& runs, size_t first = 0);
void decodeBilingualRuns(const std::string& text, std::vector<InlineRun>& runs);
}
