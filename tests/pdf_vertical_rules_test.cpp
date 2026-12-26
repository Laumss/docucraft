// Synthetic-page regression for the page-long rule helpers in
// render/pdf_content_bounds.h. Build from the repository root:
//   g++ -std=c++17 -I core tests/pdf_vertical_rules_test.cpp -o pdf_vertical_rules_test
#include <cstdint>
#include <cstdio>
#include <vector>

#include "render/pdf_content_bounds.h"

using namespace docucraft;

namespace {
constexpr int W = 720, H = 960;
constexpr int kInk = 225;   // below the paper-12 threshold

struct Page {
    std::vector<uint8_t> px = std::vector<uint8_t>((size_t)W * H, 255);
    void rect(int x0, int y0, int x1, int y1, uint8_t v = 40) {
        for (int y = y0; y < y1; ++y) for (int x = x0; x < x1; ++x) px[(size_t)y * W + x] = v;
    }
    void vline(int x, int y0 = 40, int y1 = 920) { rect(x, y0, x + 1, y1, kInk); }
    // Text lines with gaps between them, from x0 to x1.
    void text(int x0, int x1, int y0 = 100, int y1 = 860) {
        for (int y = y0; y + 12 <= y1; y += 20) rect(x0, y, x1, y + 12);
    }
    PdfContentBounds trim(int* n) const {
        return detectPdfContentBoundsWithoutEdgeRules(px.data(), W, H, 0, H, n);
    }
    PdfContentBounds plain() const { return detectPdfContentBounds(px.data(), W, H, 0, H); }
    std::vector<PdfVerticalRule> rules(int threshold = 243) const {
        return findPdfVerticalRules(px.data(), W, 0, H, threshold);
    }
};

int failures = 0;
void check(bool ok, const char* what) {
    if (!ok) { std::fprintf(stderr, "FAIL: %s\n", what); ++failures; }
}
bool same(PdfContentBounds a, PdfContentBounds b) {
    return a.left == b.left && a.right == b.right && a.top == b.top && a.bottom == b.bottom;
}
}

int main() {
    int n = -1;
    {   // No rule: identical to the plain detector.
        Page p; p.text(60, 640);
        check(same(p.trim(&n), p.plain()) && n == 0, "page without rules is unchanged");
        check(p.rules().empty(), "text lines are not rules");
    }
    {   // The case that blocked stitching: a border right of the text, taller than it.
        Page p; p.text(60, 640); p.vline(670);
        const auto b = p.trim(&n);
        check(n == 1, "right edge rule trimmed");
        check(b.right <= 642 && b.left == 59, "crop follows the text horizontally");
        check(b.top == 99 && b.bottom <= 862, "crop follows the text vertically");
    }
    {   // Both sides.
        Page p; p.text(60, 640); p.vline(30); p.vline(670);
        const auto b = p.trim(&n);
        check(n == 2 && b.left == 59 && b.right <= 642, "rules on both edges trimmed");
    }
    {   // Table or box: two or more horizontal lines run into the sides. A seam
        // may not cross them and the crop keeps them.
        Page p; p.text(60, 640); p.vline(30); p.vline(670);
        p.rect(30, 40, 671, 42); p.rect(30, 918, 671, 920);
        check(same(p.trim(&n), p.plain()) && n == 0, "closed box is kept");
        check(p.rules().empty(), "box sides are not rules");
    }
    {   // Grid table: the inner rules are not crossable either.
        Page p;
        for (int x = 60; x <= 660; x += 150) p.vline(x);
        for (int y = 40; y < 920; y += 40) p.rect(60, y, 661, y + 2);
        check(p.rules().empty(), "grid lines are not rules");
    }
    {   // One divider running into the rule goes with it; the crop ignores both.
        Page p; p.text(60, 640); p.vline(670); p.rect(50, 90, 670, 92);
        const auto b = p.trim(&n);
        check(n == 1 && b.right <= 642 && b.left == 59, "single divider does not hold the crop");
        check(p.rules().size() == 1, "rule with one divider stays crossable");
    }
    {   // A short stroke or a thick band at the rule may be content.
        Page p; p.text(60, 640); p.vline(670); p.rect(630, 90, 670, 92);
        check(same(p.trim(&n), p.plain()) && n == 0, "short stroke keeps the rule");
        Page band; band.text(60, 640); band.vline(670); band.rect(50, 90, 670, 110);
        check(same(band.trim(&n), band.plain()) && n == 0, "thick band keeps the rule");
    }
    {   // Ink next to the rule: it may belong to that content.
        Page p; p.text(60, 669); p.vline(670);
        check(same(p.trim(&n), p.plain()) && n == 0, "rule touching the text is kept");
    }
    {   // A divider between columns is no edge, but seams may still cross it.
        Page p; p.text(60, 340); p.text(380, 660); p.vline(360);
        check(same(p.trim(&n), p.plain()) && n == 0, "middle rule is kept");
        const auto r = p.rules();
        check(r.size() == 1 && r[0].x0 == 360 && r[0].x1 == 361, "middle rule found");
    }
    {   // Half a page tall: not page-long.
        Page p; p.text(60, 640); p.vline(670, 40, 480);
        check(same(p.trim(&n), p.plain()) && n == 0 && p.rules().empty(), "short rule ignored");
    }
    {   // Pictures are too wide to be rules.
        Page p; p.rect(100, 20, 300, 940);
        check(p.rules().empty(), "picture is not a rule");
        Page thick; thick.text(60, 640); thick.rect(670, 40, 680, 920);
        check(same(thick.trim(&n), thick.plain()) && n == 0, "10 column bar is not a rule");
    }
    {   // Rule alone on the page: nothing to crop to.
        Page p; p.vline(400);
        check(same(p.trim(&n), p.plain()) && n == 0, "rule-only page is kept");
    }
    {   // The text is under half as wide as the content with the rule.
        Page p; p.text(60, 200); p.vline(670);
        check(same(p.trim(&n), p.plain()) && n == 0, "narrow content keeps its rule");
    }
    {   // Dark paper: bounds are the whole body and no rule is searched.
        Page p; p.rect(0, 0, W, H, 100); p.rect(400, 0, 401, H, 10);
        check(same(p.trim(&n), p.plain()) && n == 0, "dark paper is left alone");
    }
    {   // A short band cannot tell a rule from a glyph stem.
        Page p; p.rect(100, 0, 102, 100);
        check(findPdfVerticalRules(p.px.data(), W, 0, 100, 243).empty(), "short band finds no rule");
    }
    if (failures) { std::fprintf(stderr, "%d failures\n", failures); return 1; }
    std::puts("pdf_vertical_rules_test: ok");
    return 0;
}
