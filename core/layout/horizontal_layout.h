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

class FontFace;  // render/font_face.h

struct LayoutResult {
    std::vector<PageGlyphs>     pages;
    std::vector<HeadingAnchor>  headings;
    // Page index at which each source block starts. This lets imported EPUB
    // navigation target image-only chapters as well as text headings.
    std::vector<int>            blockPageIndex;

    // An explicit break or full-page illustration may have already flushed
    // the last page. Keep trailing navigation targets on that page.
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
    // Keep only [first, end) and stop once a following page is known to exist.
    // Indices remain absolute so page numbers and paragraph breaks match export.
    LayoutResult runPreview(const Document& doc, int first, int end, bool* more);
    // Lay out one grid for placement among vertical columns, without copying its cells.
    std::vector<PageGlyphs> runTable(const Block& table);

private:
    struct Impl;
    std::unique_ptr<Impl> impl_;
};

}  // namespace docucraft

#endif
