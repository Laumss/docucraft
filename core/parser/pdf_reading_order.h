#ifndef DOCUCRAFT_PARSER_PDF_READING_ORDER_H_
#define DOCUCRAFT_PARSER_PDF_READING_ORDER_H_

// Reading order and paragraph structure of untagged PDF pages, from geometry
// alone. Pure functions (no MuPDF), unit tested in
// tests/pdf_reading_order_test.cpp.

#include <vector>

namespace docucraft {

struct ReadingBox { float x0 = 0, y0 = 0, x1 = 0, y1 = 0; };

struct ReadingOrder {
    std::vector<int> order;            // input indices in reading order
    std::vector<int> region;           // per input index: leaf region, numbered in reading order
    std::vector<ReadingBox> regions;   // bounds of each leaf region
};

// Column-aware order of one page's boxes (text lines, images, tables). A
// gutter is a vertical corridor at least minGutter wide that few boxes cross.
// Boxes crossing it (titles, wide figures) cut the page into bands; within a
// band the left column is read before the right one. Applied recursively, so
// three-column pages and columns inside bands work. Without a gutter the
// region is cut at its widest horizontal gap, else read top to bottom.
ReadingOrder readingOrder(const std::vector<ReadingBox>& boxes, float minGutter);

// One text line in reading order, for paragraph segmentation.
struct ReadingLine {
    float x0 = 0, x1 = 0;
    float baseline = 0;
    float size = 0;              // typical character size, pt
    int region = 0;              // column / band; unique across pages
    bool bold = false;           // every visible character bold
    bool sentenceEnd = false;    // ends with . ! ? 。 ！ ？ and the like
    float itemTextX = -1;        // starts with a list marker: x of the item text; -1 none
    // The marker is a number or letter ("2."), which may also be a wrapped
    // "Section 2." line: it starts an item only after a sentence end, a
    // short line, another item or a column change.
    bool itemOrdered = false;
    float firstWordW = 0;        // width of the first word (first character for CJK)
    bool breakBefore = false;    // separated by a bookmark heading or display formula
    bool mathFragment = false;   // narrow mathematical text, not a prose line
};

struct ReadingFraction {
    int numerator, denominator;  // input indices, independent of paint order
    float baseline, size;        // neighboring prose line
};

// Collapse stacked fractions before gutter detection so the two halves
// cannot be separated by a neighboring word or a column break.
std::vector<ReadingFraction> inlineFractions(const std::vector<ReadingLine>& lines,
                                            const std::vector<ReadingBox>& bars, float bodySize);

struct ReadingParagraph {
    bool item = false;           // starts with a list marker
};

// Groups lines into paragraphs. Returns the paragraph of every line;
// paragraph ids follow creation order, and a line may continue an earlier
// paragraph: a paragraph broken by a column or page change resumes after
// the footnotes that sit between (lines of another size). New paragraphs
// start on a list marker, a change of size or weight, a wide line gap, a
// short line ending a sentence, a first-line indent or outdent, centered
// lines, and at column changes unless the previous paragraph ran to the
// column edge without ending a sentence.
std::vector<int> segmentLines(const std::vector<ReadingLine>& lines,
                              std::vector<ReadingParagraph>* paragraphs);

}  // namespace docucraft

#endif
