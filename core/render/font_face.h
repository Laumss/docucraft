#ifndef DOCUCRAFT_RENDER_FONT_FACE_H_
#define DOCUCRAFT_RENDER_FONT_FACE_H_

#include <cstdint>
#include <memory>
#include <string>
#include <vector>

namespace docucraft {

class FontFace {
public:
    FontFace();
    ~FontFace();
    FontFace(const FontFace&) = delete;
    FontFace& operator=(const FontFace&) = delete;

    bool open(const std::string& path);
    bool openFromMemory(const uint8_t* data, size_t size, int index = 0);   // copies
    // Shares an already-loaded file image (no copy): one buffer can back the
    // layout face and every render worker's face.
    bool openFromMemory(std::shared_ptr<const std::vector<uint8_t>> data, int index = 0);
    bool isOpen() const;

    // Set the active size in pixels. Required before shaping or rasterising.
    bool setPixelSize(double px);

    // Native handles for HarfBuzz / FreeType callers. Opaque.
    void* freetypeFace() const;       // FT_Face (cast at call site)
    void* harfbuzzFont(double px);    // hb_font_t* sized to `px`; cached.

    // Raster a glyph into an 8-bit grayscale bitmap. Caller frees.
    struct Glyph {
        int width = 0;
        int height = 0;
        int bearingLeft = 0;
        int bearingTop  = 0;
        int advance     = 0;
        std::vector<uint8_t> pixels;  // height × width, row-major
    };
    // Synthetic styles are applied only to the rasterized outline; shaping
    // metrics remain stable so styled runs do not disturb line wrapping.
    // `rotateCw` renders the outline rotated 90° clockwise (vertical-text
    // sideways Latin); bearings are then relative to the rotated origin.
    bool renderGlyph(uint32_t glyphIndex, double px, Glyph* out,
                     bool embolden = false, bool oblique = false,
                     bool rotateCw = false);

    // Same raster, memoised per (glyph, size, style) inside this face. Body
    // text repeats a few thousand glyphs tens of thousands of times, and
    // FreeType rasterisation was most of the page cost. The pointer stays
    // valid until the next call that inserts into the cache (it is cleared
    // wholesale when it exceeds its byte budget), so use it immediately.
    // Returns nullptr when the glyph cannot be rendered.
    const Glyph* cachedGlyph(uint32_t glyphIndex, double px,
                             bool embolden = false, bool oblique = false,
                             bool rotateCw = false);
    // Glyph bitmap cache occupancy plus the number of FreeType rasterisations
    // (cache misses) and the time they took, for the render timing log.
    void glyphCacheStats(size_t* entries, size_t* bytes,
                         uint64_t* renders = nullptr, uint64_t* renderUs = nullptr) const;

    // Horizontal metrics (pixels) of one glyph: ink box relative to the
    // baseline-left origin plus the horizontal advance. Used by the vertical
    // layout to center punctuation and lay out sideways runs.
    struct HMetrics {
        float bearingX = 0;   // ink left
        float bearingY = 0;   // ink top above baseline
        float width = 0;
        float height = 0;
        float advance = 0;
    };
    bool glyphHMetrics(uint32_t glyphIndex, double px, HMetrics* out);

    // Direct cmap lookup (no shaping). 0 = the face has no glyph for it.
    // Used for short UI strings (page footer) where full HarfBuzz shaping
    // would be overkill.
    uint32_t glyphIndexForChar(uint32_t codepoint) const;

    // Vertical metrics in pixels at the given size.
    double ascender(double px) const;
    double descender(double px) const;
    double lineGap(double px) const;
    double lineHeight(double px) const { return ascender(px) - descender(px) + lineGap(px); }

    const std::vector<uint8_t>& fontData() const;

private:
    struct Impl;
    std::unique_ptr<Impl> impl_;
};

}  // namespace docucraft

#endif
