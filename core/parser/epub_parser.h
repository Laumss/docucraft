#ifndef DOCUCRAFT_PARSER_EPUB_PARSER_H_
#define DOCUCRAFT_PARSER_EPUB_PARSER_H_

#include <filesystem>

#include "../comic.h"
#include "../document.h"
#include "../logger.h"

namespace docucraft {

bool epubContainsMath(const std::filesystem::path& path);
struct EpubPreview {
    bool opening = false;
    bool partial = false;
    bool indexOnly = false;
    std::string chapter;
    std::vector<std::string> imagePaths;
};
bool parseEpub(const std::filesystem::path& path, Document* out, Logger* log,
               EpubPreview* preview = nullptr);

bool parseEpubComic(const std::filesystem::path& path, ComicDocument* doc, Logger* log,
                    bool allowEmpty = false);

}

#endif
