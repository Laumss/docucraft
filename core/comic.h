#ifndef DOCUCRAFT_COMIC_H_
#define DOCUCRAFT_COMIC_H_

#include <cstdint>
#include <string>
#include <vector>

namespace docucraft {

struct ComicPage {
    std::vector<uint8_t> data;
    std::string filename;
    int sourcePage = -1;
    int pdfObject = 0, pdfGeneration = 0;
    bool pdfWide = false;
};

struct ComicDocument {
    std::string title;
    std::string author;
    std::vector<ComicPage> pages;
};

}

#endif
