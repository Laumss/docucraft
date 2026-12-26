#ifndef DOCUCRAFT_LAYOUT_VERTICAL_LAYOUT_H_
#define DOCUCRAFT_LAYOUT_VERTICAL_LAYOUT_H_

#include <memory>

#include "../document.h"
#include "../logger.h"
#include "../options.h"
#include "font_set.h"
#include "horizontal_layout.h"
#include "line_box.h"

namespace docucraft {

class FontFace;

// Right-to-left columns; top-to-bottom glyphs within a column.
// Used for traditional CJK layout. Honors splitLandscape: when the option is
// set, the pipeline supplies pageWidth/pageHeight already rewritten to one
// book-spread leaf (e.g. 1280 × 1920 on a 1920×2560 source), and this layout
// simply fills that leaf column-major. The PDF sheet is assembled later.
class VerticalLayout {
public:
    VerticalLayout(const Options& opts, const FontSet& fonts, Logger* log);
    ~VerticalLayout();
    VerticalLayout(const VerticalLayout&) = delete;
    VerticalLayout& operator=(const VerticalLayout&) = delete;

    LayoutResult run(const Document& doc);

private:
    struct Impl;
    std::unique_ptr<Impl> impl_;
};

}  // namespace docucraft

#endif
