#ifndef DOCUCRAFT_SOURCE_EXPORT_H_
#define DOCUCRAFT_SOURCE_EXPORT_H_

#include <filesystem>
#include <string>
#include <vector>

#include "document.h"
#include "logger.h"

namespace docucraft {

bool writeSourceExport(const Document& doc, const std::string& format,
                       const std::filesystem::path& outDir, Logger* log, bool indexOnly = false,
                       bool singleChapter = false);

struct SourceSection {
    std::string title;
    int level = 1;
    int firstBlock = 0;
    int lastBlock = -1;
    int tocIndex = -1;
};

std::vector<SourceSection> buildSourceSections(const Document& doc, int pages);

void joinSplitParagraphs(Document* doc);

std::string runsPlainText(const std::vector<InlineRun>& runs, size_t first = 0);

const char* imageFileExtension(const std::vector<uint8_t>& bytes);

}

#endif
