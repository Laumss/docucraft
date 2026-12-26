#include <cstdlib>
#include <iostream>
#include <vector>
#include "render/ruling_pattern.h"
#include "pipeline/epub_mupdf_pipeline.h"

void expect(bool ok, const char* message) {
    if (ok) return;
    std::cerr << message << '\n';
    std::exit(1);
}

// No ink from glyphs: only real, adjacent body rows should produce marks.
void checkGuides(const char* style) {
    using namespace docucraft;
    Options opts;
    opts.drawRuling = true;
    opts.rulingStyle = style;
    opts.contrastBoost = 0;
    opts.pageWidth = 480;
    opts.pageHeight = 640;
    opts.marginLeft = opts.marginRight = opts.marginBottom = 20;
    opts.fontSize = 40;
    opts.lineHeightMul = 2;
    PageGlyphs page;
    std::vector<PlacedGlyph> glyphs;
    for (float y : {100.f, 180.f, 340.f, 420.f}) {
        page.lines.push_back({y - 20, y + 16, 80, 20, 460, 40});
        PlacedGlyph g{};
        g.fontPx = 40;
        g.sourceUtf8 = "a";
        g.y = y + 14;
        glyphs.push_back(g);
    }
    Bitmap8 text;
    expect(PageRaster(opts, {}, nullptr).render(page, &text), "Body guide render failed");
    Bitmap8 epub = text;
    epub.clearWhite();
    drawMupdfRuling(&epub, glyphs, opts);
    for (auto* bm : {&text, &epub}) {
        auto marked = [&](int start, int end) {
            return std::any_of(bm->pixels.begin() + start * bm->width, bm->pixels.begin() + end * bm->width,
                               [](uint8_t p) { return p != 255; });
        };
        expect(!marked(0, 100), "No guide above the first row");
        expect(marked(135, 146) && marked(375, 386), "Adjacent body rows need a guide");
        expect(!marked(180, 340), "A blank gap must be left empty");
        expect(!marked(420, bm->height), "No guide outside the final row");
    }
    if (opts.rulingStyle == "dotted") {
        expect(text.pixels == epub.pixels, "Same body grid must produce identical dots");
        const auto ink = std::count_if(text.pixels.begin(), text.pixels.end(), [](uint8_t p) { return p < 255; });
        expect(ink > 200 && ink < 700, "Dots must stay visible but sparse");
    }

    page.lines[0].column = page.lines[1].column = 0;
    page.lines[2].column = page.lines[3].column = 1;
    for (auto& line : page.lines) {
        if (line.column == 0) line.xEnd = 230;
        else line.xStart = 250;
    }
    expect(PageRaster(opts, {}, nullptr).render(page, &text), "Column guide render failed");
    for (int y = 0; y < text.height; ++y) {
        for (int x = 0; x < text.width; ++x) {
            if (text.pixels[y * text.width + x] == 255) continue;
            expect((x < 230 && y > 100 && y < 180) || (x >= 250 && y > 340 && y < 420),
                   "Bilingual guides must remain inside their own text rows");
        }
    }
}

int main() {
    checkGuides("dotted");
    checkGuides("dashed");
    constexpr int w = 80, h = 20;
    std::vector<uint8_t> dots(w * h, 255), dashes(w * h, 255);
    docucraft::paintRulingPattern(dots.data(), w, h, 4, 76, 8, 4, 6, 175, true, false);
    docucraft::paintRulingPattern(dashes.data(), w, h, 4, 76, 8, 4, 6, 175, true, true);
    expect(dots != dashes, "Dotted and dashed outputs must differ");
    int dotCount = 0, dashCount = 0;
    for (int x = 0; x < w; ++x) {
        dotCount += dots[9 * w + x] == 175;
        dashCount += dashes[9 * w + x] == 175;
        expect(dots[7 * w + x] == 255 && dashes[7 * w + x] == 255,
               "Guide must preserve the text area above it");
    }
    expect(dotCount == 28, "Round dots retain their original diameter and gray");
    expect(dashCount == 52, "Dashes form longer marks with visible gaps");
    expect(dots[8 * w + 8] == 255 && dots[9 * w + 8] == 175,
           "Legacy round dot corners stay rounded");
    auto squares = std::vector<uint8_t>(w * h, 255);
    docucraft::paintRulingPattern(squares.data(), w, h, 0, w, 8, 2, 5, 219, false, false);
    expect(squares[8 * w] == 219 && squares[9 * w] == 219,
           "EPUB square dots retain their shape and lighter gray");
    auto guarded = std::vector<uint8_t>(w * h + 2, 87);
    std::fill(guarded.begin() + 1, guarded.end() - 1, 255);
    docucraft::paintRulingPattern(guarded.data() + 1, w, h, -20, w + 20, 19, 4, 6, 175, true, true);
    expect(guarded.front() == 87 && guarded.back() == 87,
           "Clipped marks must stay inside the framebuffer");
    expect(std::all_of(guarded.begin() + 1, guarded.end() - 1,
                      [](uint8_t v) { return v == 255; }),
           "A mark crossing the bottom edge is omitted");
    docucraft::paintRulingPattern(guarded.data() + 1, w, h, -20, w + 20, 8, 4, 6, 175, true, true);
    expect(guarded.front() == 87 && guarded.back() == 87,
           "Horizontal clipping must preserve guard bytes");
    std::cout << "ruling_pattern_test: PASS\n";
}
