#ifndef DOCUCRAFT_COMIC_H_
#define DOCUCRAFT_COMIC_H_

#include <cstdint>
#include <string>
#include <vector>

namespace docucraft {

struct ComicPage {
    std::vector<uint8_t> data;    // raw image bytes (JPEG/PNG/GIF/BMP)
    std::string filename;
    int sourcePage = -1;          // first PDF page containing this image, zero-based
    // PDF preview only. An indirect image can be located without extracting it.
    int pdfObject = 0, pdfGeneration = 0;
    bool pdfWide = false;
};

struct ComicDocument {
    std::string title;
    std::string author;
    std::vector<ComicPage> pages;
};

}  // namespace docucraft

#endif
