#pragma once

#include "document.h"
#include "font_set.h"

namespace docucraft {
// Coordinates are relative to the mathematical baseline. The same box
// can be placed between paragraphs or between vertical columns.
struct MathBox {
    float width = 0, above = 0, below = 0;
    std::vector<PlacedGlyph> glyphs;
    std::vector<PageGlyphs::HRule> rules;
    float height() const { return above + below; }
    void place(PageGlyphs& page, float x, float y);
};

MathBox shapeMathText(const std::string& tex, const FontSet& fonts, float px,
                      InlineKind style = InlineKind::Text);
MathBox displayMathBox(const Block& block, const FontSet& fonts, float px, float width, float height);
}  // namespace docucraft
