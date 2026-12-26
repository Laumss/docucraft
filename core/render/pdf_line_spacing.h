#ifndef DOCUCRAFT_RENDER_PDF_LINE_SPACING_H_
#define DOCUCRAFT_RENDER_PDF_LINE_SPACING_H_

#include <cstdint>
#include <string>
#include <vector>

namespace docucraft {

// Line re-spacing for PDF raster reflow (reading presets in page-image mode).
// The region is already rendered at output scale. It is split into pieces at
// blank rows; the plan says how many blank rows go before each piece so text
// lines follow the preset's line height and paragraph spacing. Glyph shapes
// and horizontal positions are untouched: only blank rows between lines are
// added or removed, and figures, formulas and tables keep their inner spacing.
// Pure function, no MuPDF dependency.

struct SpacingGlyph {
    float x = 0;         // left edge, region pixels
    float advance = 0;   // width along the line, region pixels
    float baseline = 0;  // region pixels from the region top
    float size = 0;      // font size, region pixels
};

struct SpacingInput {
    const uint8_t* pixels = nullptr;  // region at output scale, 8-bit gray
    int width = 0;
    int height = 0;
    int stride = 0;                   // 0 = width
    std::vector<SpacingGlyph> glyphs; // horizontal text inside the region
    double lineHeight = 1.6;          // target baseline pitch, x font size
    double paraSpacingEm = 0.0;       // extra gap before a paragraph, em
};

enum class SpacingPieceKind { Line, Heading, Block };

struct SpacingPiece {
    int y0 = 0, y1 = 0;      // region rows, half-open
    int gapBefore = 0;       // output rows between the previous piece and this one
    SpacingPieceKind kind = SpacingPieceKind::Block;
    bool paragraphStart = false;
};

struct SpacingPlan {
    std::vector<SpacingPiece> pieces;
    // Gap before the first piece when it continues a partly filled page
    // (previous source page or previous column): the plan's usual line gap.
    int leadGap = 0;
};

// Empty plan when the region has no ink. debug receives a one-line summary.
SpacingPlan planLineSpacing(const SpacingInput& in, std::string* debug = nullptr);

const char* spacingPieceKindName(SpacingPieceKind kind);

}  // namespace docucraft

#endif
