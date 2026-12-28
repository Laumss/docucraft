#include "util/cancel.h"
#include "page_raster.h"
#include "ruling_pattern.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <iterator>

#include "contrast_lut.h"
#include "font_face.h"
#include "../image/image_decoder.h"
#include "../include/docucraft/presets.h"

namespace docucraft {

namespace {

void blit(Bitmap8& dst, const FontFace::Glyph& g, int penX, int penY,
          uint8_t inkGray, bool lightInk = false) {
    // Place glyph so that (penX, penY) corresponds to the baseline pen position.
    const int x0 = penX + g.bearingLeft;
    const int y0 = penY - g.bearingTop;
    // Clip once instead of testing every pixel.
    const int i0 = std::max(0, -x0), i1 = std::min(g.width, dst.width - x0);
    const int j0 = std::max(0, -y0), j1 = std::min(g.height, dst.height - y0);
    if (i0 >= i1 || j0 >= j1) return;
    for (int j = j0; j < j1; ++j) {
        const uint8_t* src = &g.pixels[(size_t)j * g.width];
        uint8_t* row = &dst.pixels[(size_t)(y0 + j) * dst.width + x0];
        for (int i = i0; i < i1; ++i) {
            const uint8_t cov = src[i];
            if (cov == 0) continue;
            // Alpha-blend the requested ink gray over the existing background.
            // Inline code uses a pre-gamma value chosen to land exactly on a
            // visible 16-level e-ink gray after the page-wide gamma pass.
            uint8_t* px = row + i;
            const uint16_t bg = *px;
            const uint16_t blended = (bg * (255 - cov) + inkGray * cov) / 255;
            *px = lightInk
                ? (uint8_t)std::max<uint16_t>(*px, blended)
                : (uint8_t)std::min<uint16_t>(*px, blended);
        }
    }
}

}  // namespace

void drawNoteDivider(Bitmap8* bitmap, NoteRegion region) {
    const int w = bitmap->width, h = bitmap->height;
    if (w <= 0 || h <= 0) return;
    const int thickness = std::max(2, std::min(w, h) / 720);
    const int extent = region.stacked ? h : w;
    const int start = std::clamp(region.divider - (region.before ? thickness : 0), 0, extent);
    const int end = std::min(extent, start + thickness);
    if (region.stacked) {
        std::fill_n(bitmap->pixels.data() + (size_t)start * w, (size_t)(end - start) * w, uint8_t(72));
    } else {
        for (int y = 0; y < h; ++y)
            std::fill_n(bitmap->pixels.data() + (size_t)y * w + start, end - start, uint8_t(72));
    }
}

PageRaster::PageRaster(const Options& opts, const FontSet& fonts, Logger* log)
    : opts_(opts), fonts_(fonts), log_(log) {}

const Bitmap8* PageRaster::background() {
    if (!bgTried_) {
        bgTried_ = true;
        bgReady_ = !opts_.backgroundPath.empty()
                && loadPageBackground(opts_, log_, &bg_);
    }
    return bgReady_ ? &bg_ : nullptr;
}

bool PageRaster::render(const PageGlyphs& page, Bitmap8* out,
                        const std::vector<ImageData>* images, int totalPages,
                        int shiftLeftPx, int pageNumberOverride) {
    if (!out || currentJobCancelled()) return false;
    // Stage timing: `mark(field)` adds the time since the previous mark.
    using Clock = std::chrono::steady_clock;
    Clock::time_point stageStart = stats_ ? Clock::now() : Clock::time_point{};
    auto mark = [&](uint64_t RasterStageUs::*field) {
        if (!stats_) return;
        const auto now = Clock::now();
        (*stats_).*field += (uint64_t)std::chrono::duration_cast<std::chrono::microseconds>(
            now - stageStart).count();
        stageStart = now;
    };
    out->width = opts_.pageWidth;
    out->height = opts_.pageHeight;
    // Always drawn on white; the page background goes in after the tone curve.
    out->pixels.assign((size_t)out->width * out->height, uint8_t(255));
    mark(&RasterStageUs::clear);

    if (opts_.preset == "note") drawNoteDivider(out, opts_.noteRegion());

    // Only adjacent body rows in the same column share a guide. Never
    // extrapolate past the first or last row, or across a blank gap.
    if (opts_.drawRuling) {
        struct Row {
            float centreY;
            float cellHeight;
            float fontPx;
            FontSlot fontSlot;
            float xStart;
            float xEnd;
            int column;
        };
        struct Rule {
            float y;
            float cellHeight;
            float xStart;
            float xEnd;
            int column;
        };
        std::vector<Row> rows;
        rows.reserve(page.lines.size());
        for (const auto& li : page.lines) {
            const float ascender = li.baseline - li.y;
            const float centreY = li.baseline - ascender * 0.45f;
            rows.push_back(Row{centreY, li.height, li.fontPx, li.fontSlot,
                               li.xStart, li.xEnd, (int)li.column});
        }
        // Bilingual pages: each column is its own grid (left rows, then
        // right rows). Full-width pages all have column -1.
        std::sort(rows.begin(), rows.end(), [](const Row& a, const Row& b) {
            if (a.column != b.column) return a.column < b.column;
            return a.centreY < b.centreY;
        });

        auto isRegularBodyRow = [&](const Row& row) {
            const bool bodySlot = row.fontSlot == FontSlot::Regular
                               || row.fontSlot == FontSlot::Fallback;
            const float sizeTolerance = std::max(1.0f, (float)opts_.fontSize * 0.08f);
            return bodySlot
                && std::abs(row.fontPx - (float)opts_.fontSize) <= sizeTolerance;
        };
        auto sharesGridStep = [&](const Row& upper, const Row& lower) {
            if (upper.column != lower.column) return false;
            if (!isRegularBodyRow(upper) || !isRegularBodyRow(lower)) return false;
            const float expected = (upper.cellHeight + lower.cellHeight) * 0.5f;
            const float actual = lower.centreY - upper.centreY;
            const float tolerance = std::max(3.0f, expected * 0.16f);
            return std::abs(actual - expected) <= tolerance;
        };

        std::vector<Rule> rules;
        rules.reserve(rows.size());
        for (size_t start = 0; start < rows.size();) {
            if (!isRegularBodyRow(rows[start])) {
                ++start;
                continue;
            }
            size_t end = start;
            while (end + 1 < rows.size() && sharesGridStep(rows[end], rows[end + 1]))
                ++end;
            if (end > start) {
                float xStart = rows[start].xStart;
                float xEnd = rows[start].xEnd;
                for (size_t i = start + 1; i <= end; ++i) {
                    xStart = std::min(xStart, rows[i].xStart);
                    xEnd = std::max(xEnd, rows[i].xEnd);
                }
                const int column = rows[start].column;
                for (size_t i = start; i < end; ++i) {
                    const float step = rows[i + 1].centreY - rows[i].centreY;
                    rules.push_back(Rule{(rows[i].centreY + rows[i + 1].centreY) * 0.5f,
                                         step, xStart, xEnd, column});
                }
            }
            start = end + 1;
        }

        int lastRuleY = -1000;
        int lastRuleColumn = -1;
        auto drawRule = [&](const Rule& rule) {
            const int lineY = (int)std::lround(rule.y);
            if (lineY < 0 || lineY >= out->height ||
                (std::abs(lineY - lastRuleY) <= 1 && rule.column == lastRuleColumn))
                return;
            lastRuleY = lineY;
            lastRuleColumn = rule.column;

            const int inset = std::max(8, (int)std::lround(rule.cellHeight * 0.08f));
            const int x0 = std::max(0, (int)std::lround(rule.xStart) + inset);
            const int x1 = std::min(out->width, (int)std::lround(rule.xEnd) - inset);
            if (opts_.rulingStyle != "dashed") {
                paintDottedRuling(out->pixels.data(), out->width, out->height, x0, x1, lineY, rule.cellHeight);
                return;
            }
            const int dot = std::max(4, (int)std::lround(rule.cellHeight * 0.065f));
            const int gap = std::max(6, (int)std::lround(rule.cellHeight * 0.12f));
            paintRulingPattern(out->pixels.data(), out->width, out->height,
                              x0, x1, lineY, dot, gap, 175, true, true);
        };

        for (const auto& rule : rules) drawRule(rule);
    }

    // Semantic block backgrounds and borders. Draw before rules/glyphs so text
    // remains crisp on top of the light gray bands.
    for (const auto& r : page.rects) {
        int x0 = std::max(0, (int)std::floor(r.x));
        int y0 = std::max(0, (int)std::floor(r.y));
        int x1 = std::min(out->width, (int)std::ceil(r.x + r.w));
        int y1 = std::min(out->height, (int)std::ceil(r.y + r.h));
        const float radius = std::max(0.0f,
            std::min(r.radius, std::min(r.w, r.h) * 0.5f));
        auto insideRounded = [](float px, float py, float left, float top,
                                float right, float bottom, float rad) {
            if (px < left || px >= right || py < top || py >= bottom) return false;
            if (rad <= 0) return true;
            float cx = std::clamp(px, left + rad, right - rad);
            float cy = std::clamp(py, top + rad, bottom - rad);
            float dx = px - cx;
            float dy = py - cy;
            return dx * dx + dy * dy <= rad * rad;
        };
        // Pixel centres in the middle rows never intersect a rounded corner.
        // Paint those as constant spans, keeping the exact test for the caps.
        if (x0 >= x1 || y0 >= y1) continue;
        const float right = r.x + r.w, bottom = r.y + r.h;
        const float bw = (float)std::max(0, r.borderWidth);
        const float innerRadius = std::max(0.0f, radius - bw);
        auto edge = [x0, x1](float pos) {
            return std::clamp((int)std::ceil(pos - 0.5f), x0, x1);
        };
        const int leftX = edge(r.x), rightX = edge(right);
        const int innerLeft = edge(r.x + bw), innerRight = edge(right - bw);
        for (int y = y0; y < y1; ++y) {
            const float py = y + 0.5f;
            if (py < r.y || py >= bottom) continue;
            uint8_t* row = out->pixels.data() + (size_t)y * out->width;
            const bool innerRow = py >= r.y + bw && py < bottom - bw;
            if (py >= r.y + radius && py <= bottom - radius &&
                (!innerRow || (py >= r.y + bw + innerRadius && py <= bottom - bw - innerRadius))) {
                auto span = [row](int start, int end, uint8_t gray) {
                    if (gray == 255) return;
                    for (int x = start; x < end; ++x) row[x] = std::min(row[x], gray);
                };
                if (!innerRow || innerLeft >= innerRight) {
                    span(leftX, rightX, r.borderGray);
                } else {
                    span(leftX, innerLeft, r.borderGray);
                    span(innerLeft, innerRight, r.fillGray);
                    span(innerRight, rightX, r.borderGray);
                }
                continue;
            }
            for (int x = leftX; x < rightX; ++x) {
                const float px = x + 0.5f;
                if (!insideRounded(px, py, r.x, r.y, right, bottom, radius)) continue;
                const bool border = bw > 0 && !insideRounded(px, py, r.x + bw, r.y + bw,
                                                            right - bw, bottom - bw, innerRadius);
                row[x] = std::min(row[x], border ? r.borderGray : r.fillGray);
            }
        }
    }

    // Solid horizontal rules (table separators, thematic breaks).
    for (const auto& hr : page.hRules) {
        int ry = (int)(hr.y + 0.5f);
        int x0 = std::max(0, (int)(hr.xStart + 0.5f));
        int x1 = std::min(out->width, (int)(hr.xEnd + 0.5f));
        for (int dy = 0; dy < hr.thickness; ++dy) {
            int y = ry + dy;
            if (y < 0 || y >= out->height) continue;
            for (int x = x0; x < x1; ++x) {
                uint8_t& px = out->pixels[y * out->width + x];
                px = std::min(px, hr.gray);
            }
        }
    }
    mark(&RasterStageUs::decor);

    for (const auto& g : page.glyphs) {
        if (currentJobCancelled()) return false;
        FontFace* face = fonts_.faceFor(g.fontSlot);
        if (!face) continue;

        // Embolden only when the layout engine tagged this glyph as needing
        // it (strong text / headings with no real Bold face). The old fallback
        // "opts_.syntheticBold → embolden all Regular glyphs" unconditionally
        // thickened every body character and is now removed.
        const bool embolden = g.syntheticBold;
        const FontFace::Glyph* rg = face->cachedGlyph(g.glyphIndex, g.fontPx,
                                                      embolden, g.oblique, g.rotated);
        if (!rg) continue;
        blit(*out, *rg, (int)(g.x + 0.5f), (int)(g.y + 0.5f), g.inkGray);
    }
    mark(&RasterStageUs::glyphs);

    // Render placed images — full 256-level grayscale, bilinear-scaled.
    // Record each drawn rect so the contrast pass can give pictures their own
    // (gentler) curve instead of the text dark-enhancement.
    std::vector<ImageRect> imageRects;
    if (images) {
        for (const auto& pi : page.images) {
            if (currentJobCancelled()) return false;
            if (pi.imageIndex < 0 || pi.imageIndex >= (int)images->size()) continue;
            const auto& imgData = (*images)[pi.imageIndex];
            if (imgData.rawBytes.empty()) continue;

            Bitmap8 decoded;
            if (!decodeToGray(imgData.rawBytes.data(), imgData.rawBytes.size(), &decoded))
                continue;

            int dstW = std::max(1, (int)(pi.w + 0.5f));
            int dstH = std::max(1, (int)(pi.h + 0.5f));
            int dstX = (int)(pi.x + 0.5f);
            int dstY = (int)(pi.y + 0.5f);
            imageRects.push_back(ImageRect{dstX, dstY, dstX + dstW, dstY + dstH});

            for (int y = 0; y < dstH; ++y) {
                int dy = dstY + y;
                if (dy < 0 || dy >= out->height) continue;
                float srcY = (y + 0.5f) * decoded.height / dstH - 0.5f;
                int sy0 = std::max(0, (int)std::floor(srcY));
                int sy1 = std::min(decoded.height - 1, sy0 + 1);
                float fy = srcY - sy0;

                for (int x = 0; x < dstW; ++x) {
                    int dx = dstX + x;
                    if (dx < 0 || dx >= out->width) continue;
                    float srcX = (x + 0.5f) * decoded.width / dstW - 0.5f;
                    int sx0 = std::max(0, (int)std::floor(srcX));
                    int sx1 = std::min(decoded.width - 1, sx0 + 1);
                    float fx = srcX - sx0;

                    float p00 = decoded.pixels[sy0 * decoded.width + sx0];
                    float p10 = decoded.pixels[sy0 * decoded.width + sx1];
                    float p01 = decoded.pixels[sy1 * decoded.width + sx0];
                    float p11 = decoded.pixels[sy1 * decoded.width + sx1];
                    float val = p00 * (1-fx)*(1-fy) + p10 * fx*(1-fy)
                              + p01 * (1-fx)*fy     + p11 * fx*fy;
                    out->pixels[dy * out->width + dx] =
                        (uint8_t)std::clamp((int)(val + 0.5f), 0, 255);
                }
            }
        }
    }

    if (currentJobCancelled()) return false;
    mark(&RasterStageUs::images);

    if (shiftLeftPx > 0)
        shiftBitmapLeftForSpread(*out, shiftLeftPx, &imageRects, opts_.preset == "note");

    // Apply the selected contrast as one absolute tone curve. Level 2 is the
    // default gamma-2 curve; lower levels are lighter and higher levels add the
    // S-curve progressively instead of stacking the full setting on gamma 2.
    uint8_t lut[256];
    buildContrastLut(opts_.contrastBoost, lut);
    uint8_t imgLut[256];
    buildImageContrastLut(opts_.imageContrastBoost, imgLut);
    if (log_) {
        char msg[160];
        std::snprintf(msg, sizeof(msg),
            "contrast level=%.0f/20 lut[128]=%d lut[200]=%d lut[50]=%d imgLevel=%.0f/20",
            std::clamp(opts_.contrastBoost, 0.0, 1.0) * 20.0,
            lut[128], lut[200], lut[50],
            std::clamp(opts_.imageContrastBoost, -0.5, 1.0) * 20.0);
        log_->log(LogLevel::Info, "page_raster", msg);
    }
    applyContrastWithImageMask(out->pixels.data(), out->width, out->height,
                               lut, imgLut, imageRects);
    mark(&RasterStageUs::tone);

    if (opts_.strokeExpand > 0.0)
        applyStrokeExpand(*out, opts_.strokeExpand, false);
    if (const Bitmap8* bg = background()) {
        compositePageBackground(out->pixels.data(), out->width, out->height,
                                bg->pixels.data(), imageRects);
    }
    // Reader-style footer: drawn after contrast/stroke/background so body
    // darkening never thickens or crushes the subtle gray progress bar and
    // page numbers, and before night-invert so dark mode inverts them cleanly.
    if (opts_.footerProgress && totalPages > 0 &&
        (!opts_.splitLandscape || (page.pageNumber & 1) != 0)) {
        const int rawPage = pageNumberOverride > 0 ? pageNumberOverride : page.pageNumber;
        const int pageNum = opts_.splitLandscape
            ? (rawPage + 1) / 2 : rawPage;
        const int pageTotal = opts_.splitLandscape
            ? (totalPages + 1) / 2 : totalPages;
        drawFooterProgress(*out, opts_, fonts_.faceFor(FontSlot::Regular),
                           fonts_.fallback, pageNum, pageTotal);
    }
    applyNightInvert(out->pixels.data(), out->width, out->height, opts_.whiteText);
    mark(&RasterStageUs::stroke);

    return true;
}

namespace {

// Minimal UTF-8 decoder for short UI strings (footer). Returns U+FFFD on
// malformed input and always advances.
uint32_t nextCodepoint(const std::string& s, size_t* i) {
    const auto c = (uint8_t)s[*i];
    if (c < 0x80) { ++*i; return c; }
    int len = 0;
    uint32_t cp = 0;
    if ((c & 0xE0) == 0xC0)      { len = 1; cp = c & 0x1F; }
    else if ((c & 0xF0) == 0xE0) { len = 2; cp = c & 0x0F; }
    else if ((c & 0xF8) == 0xF0) { len = 3; cp = c & 0x07; }
    else { ++*i; return 0xFFFD; }
    for (int k = 0; k < len; ++k) {
        if (*i + 1 >= s.size()) { *i = s.size(); return 0xFFFD; }
        const auto cc = (uint8_t)s[++*i];
        if ((cc & 0xC0) != 0x80) return 0xFFFD;
        cp = (cp << 6) | (cc & 0x3F);
    }
    ++*i;
    return cp;
}

}  // namespace

// Decodes + grayscales + cover-scales the background to the full page.
// Cover: scale so both dimensions reach the page, then center-crop the
// overflow — the page is fully painted with no white borders. The note preset
// paints only the document region (above the divider in portrait, left of it
// in landscape); the handwriting region stays plain white.
bool loadPageBackground(const Options& opts, Logger* log, Bitmap8* out) {
    if (!out) return false;
    std::ifstream ifs(std::filesystem::u8path(opts.backgroundPath), std::ios::binary);
    std::vector<uint8_t> bytes;
    if (ifs) {
        bytes.assign(std::istreambuf_iterator<char>(ifs),
                     std::istreambuf_iterator<char>());
    }
    Bitmap8 decoded;
    if (bytes.empty() || !decodeToGrayOnWhite(bytes.data(), bytes.size(), &decoded)
        || decoded.width <= 0 || decoded.height <= 0) {
        if (log) {
            log->log(LogLevel::Warn, "page_raster",
                     ("background decode failed: " + opts.backgroundPath).c_str());
        }
        return false;
    }

    const int pw = opts.pageWidth;
    const int ph = opts.pageHeight;
    if (pw <= 0 || ph <= 0) return false;
    // Painted region: the whole page, or the note document region.
    int rw = pw, rh = ph, ox = 0, oy = 0;
    if (opts.preset == "note") {
        const auto region = opts.noteRegion();
        int& extent = region.stacked ? rh : rw;
        if (region.before) {
            (region.stacked ? oy : ox) = region.divider;
            extent -= region.divider;
        } else extent = region.divider;
        if (rw <= 0 || rh <= 0) return false;
    }
    const double scale = std::max((double)rw / decoded.width,
                                  (double)rh / decoded.height);
    const int cropX = (std::max(rw, (int)std::ceil(decoded.width  * scale)) - rw) / 2;
    const int cropY = (std::max(rh, (int)std::ceil(decoded.height * scale)) - rh) / 2;
    out->width  = pw;
    out->height = ph;
    out->pixels.assign((size_t)pw * ph, uint8_t(255));
    for (int y = 0; y < rh; ++y) {
        const double srcY = (y + cropY + 0.5) / scale - 0.5;
        const int sy0 = std::clamp((int)std::floor(srcY), 0, decoded.height - 1);
        const int sy1 = std::min(sy0 + 1, decoded.height - 1);
        const double fy = srcY - std::floor(srcY);
        for (int x = 0; x < rw; ++x) {
            const double srcX = (x + cropX + 0.5) / scale - 0.5;
            const int sx0 = std::clamp((int)std::floor(srcX), 0, decoded.width - 1);
            const int sx1 = std::min(sx0 + 1, decoded.width - 1);
            const double fx = srcX - std::floor(srcX);
            const double p00 = decoded.pixels[sy0 * decoded.width + sx0];
            const double p10 = decoded.pixels[sy0 * decoded.width + sx1];
            const double p01 = decoded.pixels[sy1 * decoded.width + sx0];
            const double p11 = decoded.pixels[sy1 * decoded.width + sx1];
            const double val = p00 * (1 - fx) * (1 - fy) + p10 * fx * (1 - fy)
                             + p01 * (1 - fx) * fy       + p11 * fx * fy;
            out->pixels[(size_t)(y + oy) * pw + x + ox] =
                (uint8_t)std::clamp((int)(val + 0.5), 0, 255);
        }
    }
    if (log) {
        char msg[192];
        std::snprintf(msg, sizeof(msg),
            "background loaded: %s %dx%d -> cover %dx%d of page %dx%d",
            opts.backgroundPath.c_str(), decoded.width, decoded.height,
            rw, rh, pw, ph);
        log->log(LogLevel::Info, "page_raster", msg);
    }
    return true;
}

FooterStrip renderFooterStrip(const std::string& utf8, double fontPx,
                              bool embolden, FontFace* regular,
                              FontFace* fallback,
                              bool compactPercent) {
    FooterStrip strip;
    if (!regular) return strip;
    bool hasInk = false;
    size_t i = 0;
    while (i < utf8.size()) {
        const uint32_t cp = nextCodepoint(utf8, &i);
        if (cp == 0) continue;
        FontFace* face = regular;
        uint32_t gi = face->glyphIndexForChar(cp);
        if (gi == 0 && fallback) {
            const uint32_t fi = fallback->glyphIndexForChar(cp);
            if (fi != 0) { face = fallback; gi = fi; }
        }
        if (gi == 0) continue;   // no face covers it; skip rather than .notdef
        const double glyphPx = (compactPercent && cp == '%') ? (fontPx * 0.78) : fontPx;
        FontFace::Glyph glyph;
        if (!face->renderGlyph(gi, glyphPx, &glyph, embolden, false))
            continue;
        if (glyph.width > 0 && glyph.height > 0) {
            const int gLeft = strip.width + glyph.bearingLeft;
            const int gRight = gLeft + glyph.width;
            if (!hasInk) {
                strip.inkLeft = gLeft;
                strip.inkRight = gRight;
                hasInk = true;
            } else {
                strip.inkLeft = std::min(strip.inkLeft, gLeft);
                strip.inkRight = std::max(strip.inkRight, gRight);
            }
            strip.capHeight = std::max(strip.capHeight, glyph.bearingTop);
        }
        strip.width += glyph.advance;
        strip.glyphs.push_back(std::move(glyph));
    }
    if (!hasInk) {
        strip.inkLeft = 0;
        strip.inkRight = strip.width;
    }
    return strip;
}

void formatFooterLabels(int pageNumber, int totalPages,
                        std::string* left, std::string* right) {
    const int safeTotal = std::max(1, totalPages);
    const int safePage = std::clamp(pageNumber, 1, safeTotal);
    char buf[64];
    if (left) {
        std::snprintf(buf, sizeof(buf), "%d / %d", safePage, safeTotal);
        *left = buf;
    }
    if (right) {
        const int pct = std::clamp(
            (int)std::lround(safePage * 100.0 / safeTotal), 0, 100);
        std::snprintf(buf, sizeof(buf), "%d%%", pct);
        *right = buf;
    }
}

void drawFooterStrips(Bitmap8& bm, const Options& opts,
                      const FooterStrip& left, const FooterStrip& right,
                      int pageNumber, int totalPages) {
    if (bm.width <= 0 || bm.height <= 0 || totalPages <= 0) return;
    const double fp = footerFontPx(opts);
    const int bottomInset = footerBottomInsetPx(opts);
    const int horizontalInset = footerHorizontalInsetPx(opts);

    // Single horizontal row anchored to the Supernote native indicator baseline
    // (~1.2% from the bottom edge): "N / Total   ━━━━───────   P%".
    const int baseline = std::clamp(bm.height - bottomInset, 1, bm.height - 2);
    const int x0 = std::clamp(horizontalInset, 0, bm.width);
    const int x1 = std::clamp(bm.width - horizontalInset, x0, bm.width);

    constexpr uint8_t kTextGray = 102;
    const int leftStart = x0 - left.inkLeft;
    int penX = leftStart;
    for (const auto& glyph : left.glyphs) {
        blit(bm, glyph, penX, baseline, kTextGray);
        penX += glyph.advance;
    }
    const int leftEdge = x0 + std::max(0, left.inkRight - left.inkLeft);

    const int rightStart = x1 - right.inkRight;
    penX = rightStart;
    for (const auto& glyph : right.glyphs) {
        blit(bm, glyph, penX, baseline, kTextGray);
        penX += glyph.advance;
    }
    const int rightEdge = x1 - std::max(0, right.inkRight - right.inkLeft);

    const int gap = std::max(6, (int)std::lround(fp * 0.85));
    const int barX0 = leftEdge + gap;
    const int barX1 = rightEdge - gap;
    const int trackW = barX1 - barX0;
    if (trackW >= 24) {
        const int capH = std::max({left.capHeight, right.capHeight, (int)std::lround(fp * 0.68)});
        const int barH = std::max(2, (int)std::lround(bm.height / 850.0));
        const int barY = std::clamp(
            baseline - (int)std::lround(capH * 0.46) - barH / 2,
            0, std::max(0, bm.height - barH));
        const double ratio = std::clamp(
            (double)pageNumber / std::max(1, totalPages), 0.0, 1.0);
        const int fillW = std::clamp((int)std::lround(trackW * ratio), 0, trackW);
        constexpr uint8_t kTrackGray = 216;
        constexpr uint8_t kFillGray = 108;
        for (int y = barY; y < std::min(bm.height, barY + barH); ++y) {
            uint8_t* row = bm.pixels.data() + (size_t)y * bm.width;
            for (int x = barX0; x < barX0 + fillW; ++x)
                row[x] = std::min(row[x], kFillGray);
            for (int x = barX0 + fillW; x < barX1; ++x)
                row[x] = std::min(row[x], kTrackGray);
        }
    }
}

void drawFooterProgress(Bitmap8& bm, const Options& opts, FontFace* regular,
                        FontFace* fallback, int pageNumber, int totalPages) {
    std::string left, right;
    formatFooterLabels(pageNumber, totalPages, &left, &right);
    const double fp = footerFontPx(opts);
    drawFooterStrips(bm, opts,
                     renderFooterStrip(left, fp, false, regular, fallback, false),
                     renderFooterStrip(right, fp, false, regular, fallback, true),
                     pageNumber, totalPages);
}

namespace {

// blend[source * 256 + expanded] is the per-pixel formula evaluated once for
// every pair, so the result matches the direct computation exactly. The
// table depends only on (amount, lightInk), so each thread keeps its last one.
const uint8_t* strokeBlendTable(double amount, bool lightInk) {
    struct Cache {
        double amount = -1.0;
        bool lightInk = false;
        std::vector<uint8_t> table;
    };
    thread_local Cache cache;
    if (cache.table.empty() || cache.amount != amount || cache.lightInk != lightInk) {
        cache.table.resize(256 * 256);
        for (int source = 0; source < 256; ++source)
            for (int expanded = 0; expanded < 256; ++expanded) {
                const int blended = (int)std::lround(source + (expanded - source) * amount);
                cache.table[source * 256 + expanded] = (uint8_t)std::clamp(blended, 0, 255);
            }
        cache.amount = amount;
        cache.lightInk = lightInk;
    }
    return cache.table.data();
}

inline uint64_t load8(const uint8_t* p) { uint64_t v; std::memcpy(&v, p, 8); return v; }
inline void store8(uint8_t* p, uint64_t v) { std::memcpy(p, &v, 8); }

template <bool Light>
inline uint8_t strokePick(uint8_t a, uint8_t b) {
    return Light ? std::max(a, b) : std::min(a, b);
}

// 8 bytes of all three taps equal to the paper value (255 for dark ink, 0 for
// light ink): the extreme is paper too, so the stretch needs no per-pixel work.
template <bool Light>
inline bool allPaper(uint64_t a, uint64_t b, uint64_t c) {
    return Light ? ((a | b | c) == 0) : ((a & b & c) == ~0ULL);
}

// Horizontal 3-tap extreme of one row (edges clamp to the image).
template <bool Light>
void strokeRowExtreme(const uint8_t* in, uint8_t* out, int W) {
    constexpr uint64_t kPaper = Light ? 0ULL : ~0ULL;
    if (W == 1) { out[0] = in[0]; return; }
    out[0] = strokePick<Light>(in[0], in[1]);
    int x = 1;
    for (; x + 9 <= W; x += 8) {          // taps in[x-1 .. x+8] all inside the row
        if (allPaper<Light>(load8(in + x - 1), load8(in + x), load8(in + x + 1))) {
            store8(out + x, kPaper);
            continue;
        }
        for (int i = 0; i < 8; ++i)
            out[x + i] = strokePick<Light>(
                strokePick<Light>(in[x + i - 1], in[x + i]), in[x + i + 1]);
    }
    for (; x + 1 < W; ++x)
        out[x] = strokePick<Light>(strokePick<Light>(in[x - 1], in[x]), in[x + 1]);
    out[W - 1] = strokePick<Light>(in[W - 2], in[W - 1]);
}

// The 3x3 extreme is separable: horizontal pass, then vertical pass over a
// rolling window of three horizontally-expanded rows (y-1, y, y+1), so the
// page is read about twice and no page-sized scratch buffer is needed. Row y
// is overwritten in place only after its own horizontal pass was taken.
template <bool Light>
void strokeExpandImpl(Bitmap8& bm, const uint8_t* blend) {
    const int W = bm.width, H = bm.height;
    std::vector<uint8_t> ring((size_t)W * 3);
    uint8_t* rows[3] = { ring.data(), ring.data() + W, ring.data() + 2 * (size_t)W };
    strokeRowExtreme<Light>(bm.pixels.data(), rows[1], W);
    std::memcpy(rows[0], rows[1], (size_t)W);                 // clamp above row 0
    for (int y = 0; y < H; ++y) {
        if (y + 1 < H)
            strokeRowExtreme<Light>(bm.pixels.data() + (size_t)(y + 1) * W, rows[2], W);
        else
            std::memcpy(rows[2], rows[1], (size_t)W);         // clamp below last row
        const uint8_t* up = rows[0];
        const uint8_t* mid = rows[1];
        const uint8_t* down = rows[2];
        uint8_t* row = bm.pixels.data() + (size_t)y * W;
        int x = 0;
        for (; x + 8 <= W; x += 8) {
            // mid is the extreme over a window containing the source pixel, so
            // paper in all taps means expanded == source: blend is the identity.
            if (allPaper<Light>(load8(up + x), load8(mid + x), load8(down + x))) continue;
            for (int i = 0; i < 8; ++i) {
                const uint8_t expanded = strokePick<Light>(
                    strokePick<Light>(up[x + i], mid[x + i]), down[x + i]);
                const uint8_t src = row[x + i];
                if (expanded != src) row[x + i] = blend[(size_t)src * 256 + expanded];
            }
        }
        for (; x < W; ++x) {
            const uint8_t expanded = strokePick<Light>(strokePick<Light>(up[x], mid[x]), down[x]);
            const uint8_t src = row[x];
            if (expanded != src) row[x] = blend[(size_t)src * 256 + expanded];
        }
        uint8_t* t = rows[0]; rows[0] = rows[1]; rows[1] = rows[2]; rows[2] = t;
    }
}

}  // namespace

void applyStrokeExpand(Bitmap8& bm, double strokeExpand, bool lightInk) {
    if (strokeExpand <= 0.0) return;
    // UI levels 0..10 map to 0.00..0.10 here. Level 10 is one full
    // 3x3 channel expansion; lower levels blend toward that result.
    const double amount = std::clamp(strokeExpand / 0.1, 0.0, 1.0);
    const int W = bm.width;
    const int H = bm.height;
    if (W <= 0 || H <= 0 || bm.pixels.size() < (size_t)W * H) return;
    const uint8_t* blend = strokeBlendTable(amount, lightInk);
    if (lightInk) strokeExpandImpl<true>(bm, blend);
    else          strokeExpandImpl<false>(bm, blend);
}

void shiftBitmapLeftForSpread(Bitmap8& bm, int dx,
                              std::vector<ImageRect>* imageRects,
                              bool restoreNoteDivider) {
    if (dx <= 0 || dx >= bm.width || bm.width <= 0 || bm.height <= 0) return;
    if (bm.pixels.size() < (size_t)bm.width * bm.height) return;
    const int keep = bm.width - dx;
    for (int y = 0; y < bm.height; ++y) {
        uint8_t* row = bm.pixels.data() + (size_t)y * bm.width;
        std::memmove(row, row + dx, (size_t)keep);
        std::fill_n(row + keep, dx, uint8_t(255));
    }
    if (restoreNoteDivider && bm.height >= bm.width) {
        const int thick = std::max(2, std::min(bm.width, bm.height) / 720);
        const int y0 = noteDividerPosition(bm.height);
        for (int y = y0; y < std::min(bm.height, y0 + thick); ++y)
            std::fill_n(bm.pixels.data() + (size_t)y * bm.width + keep, dx, uint8_t(72));
    }
    if (imageRects) {
        for (auto& r : *imageRects) {
            r.x0 = std::clamp(r.x0 - dx, 0, bm.width);
            r.x1 = std::clamp(r.x1 - dx, 0, bm.width);
        }
    }
}

}  // namespace docucraft
