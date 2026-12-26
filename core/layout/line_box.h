#ifndef DOCUCRAFT_LAYOUT_LINE_BOX_H_
#define DOCUCRAFT_LAYOUT_LINE_BOX_H_

#include <cstdint>
#include <memory>
#include <string>
#include <vector>

namespace docucraft {

enum class FontSlot : uint8_t {
    Regular  = 0,
    Bold     = 1,
    Mono     = 2,
    Fallback = 3,
    // EPUB font roles. Sans carries 黑体 semantics
    // (b/td/h5 in CJK publisher CSS), Kai carries 楷体/仿宋 (quotes, notes).
    // Unconfigured slots degrade: Sans→Bold→Regular, Kai→Regular.
    Sans     = 4,
    Kai      = 5,
    // Book-embedded fonts (resolved per family at parse time). The layout
    // maps these indices into its per-document embedded font table.
    Embedded0 = 8,   // Embedded0 + N == embedded font N, N < kMaxEmbedded
};

constexpr int kMaxEmbeddedFonts = 8;

inline bool isEmbeddedSlot(FontSlot s) {
    return (uint8_t)s >= (uint8_t)FontSlot::Embedded0
        && (uint8_t)s <  (uint8_t)FontSlot::Embedded0 + kMaxEmbeddedFonts;
}
inline int embeddedIndex(FontSlot s) {
    return (int)((uint8_t)s - (uint8_t)FontSlot::Embedded0);
}
inline FontSlot embeddedSlot(int idx) {
    return (FontSlot)((uint8_t)FontSlot::Embedded0 + idx);
}

struct PlacedGlyph {
    uint32_t    glyphIndex;
    float       x;
    float       y;
    float       advance;
    FontSlot    fontSlot;
    float       fontPx;
    bool        syntheticBold = false;
    bool        oblique = false;
    // Vertical layout: glyph drawn rotated 90° clockwise (sideways Latin /
    // digits). (x, y) is then the rotated origin: top of the glyph's cell on
    // the column's baseline line; the glyph extends downward by its
    // horizontal advance.
    bool        rotated = false;
    // Vertical punctuation drawn with its ink centred in the cell: (x, y)
    // was shifted for rendering, so the text layer uses the cell's upright
    // origin kept here instead.
    bool        hasTextOrigin = false;
    float       textX = 0;
    float       textY = 0;
    uint8_t     inkGray = 0;    // pre-gamma gray; 0 = black
    std::string sourceUtf8;     // the UTF-8 substring this glyph cluster covers
    // One immutable target per linked run, including runs split across pages.
    // The cached layout may outlive temporary runs built for tables and columns.
    std::shared_ptr<const std::string> linkTarget;

    static std::shared_ptr<const std::string> shareLink(const std::string& target) {
        return target.empty() ? nullptr : std::make_shared<const std::string>(target);
    }

    // MuPDF EPUB text extraction keeps the originating structured-text block
    // geometry here. The ruling pass uses it to recognize side floats and
    // shorten guide lines before decorated callouts/columns.
    uint32_t    textBlockId = 0xFFFFFFFFu;
    float       blockX0 = 0;
    float       blockY0 = 0;
    float       blockX1 = 0;
    float       blockY1 = 0;
};

struct PlacedImage {
    int   imageIndex;
    float x, y;
    float w, h;
};

struct PageGlyphs {
    int                       pageNumber = 0;     // 1-based; assigned at flush
    std::vector<PlacedGlyph>  glyphs;

    struct LineInfo {
        float y;            // top of line
        float baseline;     // baseline y
        float height;       // line height
        float xStart;       // left edge
        float xEnd;         // right edge (content width)
        float fontPx = 0;   // dominant text size on this line
        FontSlot fontSlot = FontSlot::Regular; // dominant font role
        // Bilingual column (0 left, 1 right); -1 = full content width.
        // Ruling groups rows per column.
        int8_t column = -1;
    };
    std::vector<LineInfo>     lines;

    struct TextSpan {
        std::string utf8;
        float x, y, w, h;
        float fontSize = 0;
        float baseline = 0;
        FontSlot fontSlot = FontSlot::Regular;
    };
    std::vector<TextSpan>     textSpans;
    std::vector<PlacedImage>  images;

    // Filled/bordered rectangles used by semantic block styling (code blocks,
    // table header bands). A border width of 0 draws fill only.
    struct Rect {
        float x, y, w, h;
        uint8_t fillGray = 255;
        uint8_t borderGray = 180;
        int borderWidth = 0;
        float radius = 0;
    };
    std::vector<Rect> rects;

    // Solid horizontal rules (table separators, thematic breaks).
    struct HRule {
        float y;
        float xStart;
        float xEnd;
        uint8_t gray = 180;     // pixel value (0=black, 255=white)
        int   thickness = 2;
    };
    std::vector<HRule>        hRules;
};

struct HeadingAnchor {
    std::string title;
    int         level;
    int         pageIndex0;
    float       yOnPage;
};

}  // namespace docucraft

#endif
