#ifndef DOCUCRAFT_PDF_TEXT_BOXES_H_
#define DOCUCRAFT_PDF_TEXT_BOXES_H_

#include <vector>

namespace docucraft {

std::vector<float> pdfTextLineBoxes(const char* utf8Path, int page);

}

#endif
