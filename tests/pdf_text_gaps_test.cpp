// Regression for findPdfTextLineGap (render/pdf_text_gaps.h). Build from the
// repository root:
//   g++ -std=c++17 -I core tests/pdf_text_gaps_test.cpp -o pdf_text_gaps_test
#include <cstdio>
#include <vector>

#include "render/pdf_text_gaps.h"

using namespace docucraft;

namespace {
constexpr int W = 2000;   // low = 20, high = 100 pixels

// Text lines of `line` rows at `ink` pixels, separated by `gap` rows at `speck`.
std::vector<int> text(int lines, int line, int gap, int ink = 700, int speck = 0) {
    std::vector<int> rows;
    for (int i = 0; i < lines; ++i) {
        rows.insert(rows.end(), line, ink);
        rows.insert(rows.end(), gap, speck);
    }
    return rows;
}

int failures = 0;
void check(bool ok, const char* what) {
    if (!ok) { std::fprintf(stderr, "FAIL: %s\n", what); ++failures; }
}
}

int main() {
    {   // Dense text: the last gap, at its middle.
        const auto rows = text(10, 12, 2);
        const int cut = findPdfTextLineGap(rows, W);
        check(cut == 139, "last gap of dense text");
    }
    {   // Scan: specks in every gap, and the band ending inside a line.
        auto rows = text(8, 14, 3, 500, 12);
        rows.insert(rows.end(), 5, 500);
        const int cut = findPdfTextLineGap(rows, W);
        check(cut >= 133 && cut < 136, "speckled gap of a scan");
    }
    {   // Band ending in a gap: still a gap.
        const auto rows = text(5, 10, 4);
        check(findPdfTextLineGap(rows, W) == 68, "gap at the end of the band");
    }
    {   // Two lines cannot tell text from a picture.
        check(findPdfTextLineGap(text(2, 12, 2), W) == -1, "two lines are not enough");
    }
    {   // A photo has no gaps.
        check(findPdfTextLineGap(std::vector<int>(400, 1500), W) == -1, "photo");
    }
    {   // Line art: sparse rows only, never a line of ink.
        std::vector<int> rows(400, 8);
        for (int y = 0; y < 400; y += 37) rows[y] = 60;
        check(findPdfTextLineGap(rows, W) == -1, "sparse line art");
    }
    {   // Text followed by a chart's sparse rows: the cut stays in the text.
        auto rows = text(6, 12, 2);
        const int textEnd = (int)rows.size();
        rows.insert(rows.end(), 200, 8);
        rows.insert(rows.end(), 3, 700);
        const int cut = findPdfTextLineGap(rows, W);
        check(cut >= 0 && cut < textEnd - 2, "tall sparse run is no gap");
    }
    {   // Two columns: the last gap holds one column's descenders, an earlier one is clean.
        auto rows = text(5, 12, 3);
        const int cleanEnd = (int)rows.size();
        rows.insert(rows.end(), 12, 700);
        rows.insert(rows.end(), {15, 15, 15});
        rows.insert(rows.end(), 12, 700);
        const int cut = findPdfTextLineGap(rows, W);
        check(cut >= cleanEnd - 3 && cut < cleanEnd, "clean gap wins over a later dusty one");
    }
    {   // No clean gap: the row with the least ink of the last gap.
        auto rows = text(4, 12, 3, 700, 15);
        rows.insert(rows.end(), 12, 700);
        rows.insert(rows.end(), {18, 9, 18});
        rows.insert(rows.end(), 12, 700);
        const int gapStart = (int)rows.size() - 15;
        check(findPdfTextLineGap(rows, W) == gapStart + 1, "least ink inside the gap");
    }
    {   // Empty band.
        check(findPdfTextLineGap({}, W) == -1, "empty band");
    }
    if (failures) { std::fprintf(stderr, "%d failures\n", failures); return 1; }
    std::puts("pdf_text_gaps_test: ok");
    return 0;
}
