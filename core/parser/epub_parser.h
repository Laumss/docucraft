#ifndef DOCUCRAFT_PARSER_EPUB_PARSER_H_
#define DOCUCRAFT_PARSER_EPUB_PARSER_H_

#include <filesystem>

#include "../comic.h"
#include "../document.h"
#include "../logger.h"

namespace docucraft {

// Detect content requiring semantic formula handling before the default
// engine flattens MathML and TeX into ordinary page text.
bool epubContainsMath(const std::filesystem::path& path);
// Opening previews read only a prefix of the spine. A complete parse always
// replaces this temporary layout before enabling chapter navigation.
struct EpubPreview {
    bool opening = false;
    bool partial = false;
    bool indexOnly = false;
    std::string chapter;
    std::vector<std::string> imagePaths; // ZIP names in image-index order
};
bool parseEpub(const std::filesystem::path& path, Document* out, Logger* log,
               EpubPreview* preview = nullptr);

// Extract images from a comic/manga EPUB into a ComicDocument.
// Enumerates all image entries in the ZIP, sorted by name.
bool parseEpubComic(const std::filesystem::path& path, ComicDocument* doc, Logger* log,
                    bool allowEmpty = false);

}  // namespace docucraft

#endif
