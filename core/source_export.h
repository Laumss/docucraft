#ifndef DOCUCRAFT_SOURCE_EXPORT_H_
#define DOCUCRAFT_SOURCE_EXPORT_H_

#include <filesystem>
#include <string>
#include <vector>

#include "document.h"
#include "logger.h"

namespace docucraft {

// Writes the parsed document for a translation job (ink_extract):
// <outDir>/source.json with one entry per block plus a section list, and
// the pictures the blocks use as <outDir>/img_<n>.<ext> (source bytes).
// Sections include their descendants. Text and table cells preserve inline
// markup. Code and display equations retain their source text.
bool writeSourceExport(const Document& doc, const std::string& format,
                       const std::filesystem::path& outDir, Logger* log, bool indexOnly = false,
                       bool singleChapter = false);

// A section of the parsed document. The range firstBlock..lastBlock is
// inclusive and contains all descendants.
struct SourceSection {
    std::string title;
    int level = 1;
    int firstBlock = 0;
    int lastBlock = -1;
    int tocIndex = -1;
};

// Sections from the PDF outline, the EPUB navigation, headings, or chunks of
// 20 source pages or 20000 characters, sorted by firstBlock. Block 0 always
// starts a section. `pages` is the source page count (largest
// sourceSpineIndex + 1). Empty when the job is cancelled.
std::vector<SourceSection> buildSourceSections(const Document& doc, int pages);

// Re-joins paragraphs the reflow parser split mid-sentence: a paragraph
// that does not end a sentence followed by one starting with a lowercase
// Latin letter. Translation works per paragraph, so a split sentence would
// be translated as two fragments.
void joinSplitParagraphs(Document* doc);

// Text of runs from index `first` on: LineBreak becomes '\n', ruby
// annotations are dropped, everything else is kept as plain text.
std::string runsPlainText(const std::vector<InlineRun>& runs, size_t first = 0);

// File extension (no dot) for image bytes, by magic number; "bin" if unknown.
const char* imageFileExtension(const std::vector<uint8_t>& bytes);

}  // namespace docucraft

#endif
