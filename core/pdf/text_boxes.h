#ifndef DOCUCRAFT_PDF_TEXT_BOXES_H_
#define DOCUCRAFT_PDF_TEXT_BOXES_H_

#include <vector>

namespace docucraft {

// Line boxes of the text on PDF page `page` (0-based), visible and invisible
// text alike: DocuCraft's raster pages keep their words as an invisible layer
// over the page image. Four floats per line (left, top, right, bottom) as
// fractions of the page box, origin top-left, in the page's displayed
// orientation. Empty when the page has no text or cannot be read.
// `utf8Path` goes to MuPDF as is (it expects UTF-8 on Windows too).
std::vector<float> pdfTextLineBoxes(const char* utf8Path, int page);

}  // namespace docucraft

#endif  // DOCUCRAFT_PDF_TEXT_BOXES_H_
