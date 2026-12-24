#ifndef DOCUCRAFT_LAYOUT_HORIZONTAL_LAYOUT_H_
#define DOCUCRAFT_LAYOUT_HORIZONTAL_LAYOUT_H_

#include <memory>
#include <vector>

#include "../document.h"
#include "../logger.h"
#include "../options.h"
#include "font_set.h"
#include "line_box.h"

namespace docucraft {

class FontFace;

struct LayoutResult {
    std::vector<PageGlyphs>     pages;
    std::vector<HeadingAnchor>  headings;
    std::vector<int>            blockPageIndex;

    void clampTrailingAnchors() {
        if (pages.empty()) return;
        const int last = static_cast<int>(pages.size()) - 1;
        for (auto it = blockPageIndex.rbegin(); it != blockPageIndex.rend() && *it > last; ++it)
            *it = last;
    }
};

class HorizontalLayout {
public:
    HorizontalLayout(const Options& opts, const FontSet& fonts, Logger* log);
    ~HorizontalLayout();
    HorizontalLayout(const HorizontalLayout&) = delete;
    HorizontalLayout& operator=(const HorizontalLayout&) = delete;

    LayoutResult run(const Document& doc);
    LayoutResult runPreview(const Document& doc, int first, int end, bool* more);
    std::vector<PageGlyphs> runTable(const Block& table);

private:
    struct Impl;
    std::unique_ptr<Impl> impl_;
};

}

#endif
