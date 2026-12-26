#include "display_math.h"
#include "util/cancel.h"

#include <algorithm>
#include <cmath>
#include <cctype>
#include <string_view>

namespace docucraft {
namespace {
using View = std::string_view;

void moveInk(MathBox& box, float x, float y, std::vector<PlacedGlyph>& glyphs,
             std::vector<PageGlyphs::HRule>& rules) {
    for (auto& g : box.glyphs) {
        g.x += x;
        g.y += y;
        glyphs.push_back(std::move(g));
    }
    for (auto r : box.rules) {
        r.xStart += x;
        r.xEnd += x;
        r.y += y;
        rules.push_back(r);
    }
}

void add(MathBox& box, MathBox& part, float x, float y) {
    box.width = std::max(box.width, x + part.width);
    box.above = std::max(box.above, part.above - y);
    box.below = std::max(box.below, part.below + y);
    moveInk(part, x, y, box.glyphs, box.rules);
}

bool argument(View tex, size_t& i, View& out) {
    while (i < tex.size() && std::isspace((unsigned char)tex[i])) ++i;
    if (i == tex.size() || tex[i] != '{') return false;
    size_t start = ++i;
    int braces = 1;
    for (; i < tex.size(); ++i) {
        if (tex[i] == '\\') ++i;
        else if (tex[i] == '{') ++braces;
        else if (tex[i] == '}' && --braces == 0) {
            out = tex.substr(start, i++ - start);
            return !out.empty();
        }
    }
    return false;
}

// Compose common display structures directly from shaped text. Do not
// invoke an external TeX process or turn a live formula into a bitmap.
MathBox compose(View tex, const FontSet& fonts, float px, int depth,
                InlineKind style = InlineKind::Text) {
    MathBox box;
    size_t start = 0;
    auto plain = [&](size_t end) {
        if (start == end) return;
        auto term = shapeMathText(std::string(tex.substr(start, end-start)), fonts, px, style);
        add(box, term, box.width, 0);
    };
    for (size_t i = 0; depth < 16 && i < tex.size(); ++i) {
        if (currentJobCancelled()) return {};
        if (tex[i] == '^' || tex[i] == '_') {
            // Consume the entire script before looking for fractions or
            // radicals. Their rules and both parts move with the script.
            size_t end = i + 1;
            View group;
            if (!argument(tex, end, group)) continue;
            plain(i);
            const float x = box.width;
            auto script = [&](char op, View body) {
                auto term = compose(body, fonts, std::max(8.f, px * .72f), depth+1, style);
                float shift = op == '^' ? -.42f * px : .24f * px;
                if (!term.rules.empty()) {
                    shift = op == '^' ? std::min(shift, -term.below - .15f * px)
                                      : std::max(shift, term.above + .08f * px);
                }
                add(box, term, x, shift);
            };
            script(tex[i], group);
            // Superscript and subscript of one base share their left edge.
            if (end < tex.size() && tex[end] == (tex[i] == '^' ? '_' : '^')) {
                size_t next = end + 1;
                if (argument(tex, next, group)) {
                    script(tex[end], group);
                    end = next;
                }
            }
            start = end;
            i = end - 1;
            continue;
        }
        if (tex[i] != '\\' && tex[i] != '{') continue;
        size_t end = i;
        View command;
        if (tex[i] == '\\') {
            ++end;
            while (end < tex.size() && std::isalpha((unsigned char)tex[end])) ++end;
            if (end == i+1) { ++i; continue; } // escaped brace or other literal
            command = tex.substr(i+1, end-i-1);
        }
        View a, b;
        // Only split a text run at a complete group boundary. Styles
        // apply to the whole subtree, including scripts and fractions.
        if (command.empty() || command == "mathbf" || command == "mathit" ||
            command == "mathrm" || command == "text" || command == "operatorname") {
            if (!argument(tex, end, a)) continue;
            plain(i);
            const auto child = command.empty() ? style :
                               command == "mathbf" ? InlineKind::Strong :
                               command == "mathit" ? InlineKind::Emphasis : InlineKind::Text;
            auto group = compose(a, fonts, px, depth+1, child);
            add(box, group, box.width, 0);
            start = end;
            i = end - 1;
            continue;
        }
        const bool root = command == "sqrt";
        if (!root && command != "frac" && command != "dfrac" && command != "tfrac") {
            // Other macros (accents, etc.) belong to the inline shaper.
            // Keep their arguments intact, even if they contain scripts.
            while (argument(tex, end, a)) i = end - 1;
            continue;
        }
        if (!argument(tex, end, a) || (!root && !argument(tex, end, b))) continue;
        plain(i);
        const int stroke = std::max(1, (int)std::round(px * .05f));
        const float gap = std::max(2.f, px * .12f);
        if (root) {
            auto radicand = compose(a, fonts, px, depth+1, style);
            auto sign = shapeMathText("√", fonts, std::max(px, radicand.height() + gap));
            add(box, sign, box.width, radicand.below - sign.below);
            const float x = box.width;
            add(box, radicand, x, 0);
            box.above = std::max(box.above, radicand.above + gap);
            box.rules.push_back({-radicand.above-gap, x-1, box.width, 0, stroke});
        } else {
            const float size = std::max(8.f, px * .84f);
            auto top = compose(a, fonts, size, depth+1, style);
            auto bottom = compose(b, fonts, size, depth+1, style);
            const float width = std::max(top.width, bottom.width) + gap * 2;
            const float left = box.width + gap * .5f;
            const float axis = -px * .26f;
            add(box, top, left + (width-top.width) * .5f, axis - gap - top.below);
            add(box, bottom, left + (width-bottom.width) * .5f, axis + stroke + gap + bottom.above);
            box.rules.push_back({axis, left, left + width, 0, stroke});
            box.width = left + width + gap * .5f;
        }
        start = end;
        i = end - 1;
    }
    plain(tex.size());
    return box;
}
}  // namespace

void MathBox::place(PageGlyphs& page, float x, float y) {
    moveInk(*this, x, y + above, page.glyphs, page.hRules);
}

MathBox displayMathBox(const Block& block, const FontSet& fonts, float px, float width, float height) {
    if (block.runs.empty() || block.runs[0].mathSource.empty()) return {};
    auto box = compose(block.runs[0].mathSource, fonts, px, 0);
    // Keep the existing line-wrapping path for very long expressions.
    if (box.width > width || box.height() > height) return {};
    return box;
}
}  // namespace docucraft
