#include "render/sample_preview.h"

#include <algorithm>
#include <array>
#include <cctype>
#include <cmath>
#include <cstring>
#include <memory>
#include <string>
#include <mupdf/fitz.h>

#include "image/image_decoder.h"
#include "layout/vertical_layout.h"
#include "parser/zh_convert.h"
#include "pipeline/comic_pipeline.h"
#include "pipeline/pipeline_utils.h"
#include "pipeline/text_pipeline.h"
#include "render/page_raster.h"
#include "render/pdf_bitmap_processor.h"
#include "util/cancel.h"

namespace docucraft {
namespace {

Bitmap8 paper(int width, int height) {
    return {width, height, std::vector<uint8_t>((size_t)width * height, 255)};
}

bool validSize(int width, int height) {
    // The rasterizer indexes pixels with signed ints. Reject unbounded
    // allocations from caller-provided JSON before invoking layout.
    return width > 0 && height > 0 && width <= 16384 && height <= 16384 &&
           (int64_t)width * height <= 64 * 1024 * 1024;
}

#if DOCUCRAFT_HAS_TEXT_MODE
using Passage = std::array<const char*, 6>;
constexpr Passage simplified{
    "潮间带的清晨", "天还没亮，海风已经翻开了记录本。我们沿着退潮留下的水线，寻找昨夜埋下的标记。",
    "六点一刻，", "岩石上最后一层薄雾散去，露出一小片银色的沙滩。", "“听，浪花在石缝里。”",
    "回程时，远处的灯塔熄了灯。白鹭停在浅滩上，影子随着水纹慢慢变长。"};
constexpr Passage traditional{
    "潮間帶的清晨", "天還沒亮，海風已經翻開了記錄本。我們沿著退潮留下的水線，尋找昨夜埋下的標記。",
    "六點一刻，", "岩石上最後一層薄霧散去，露出一小片銀色的沙灘。", "「聽，浪花在石縫裡。」",
    "回程時，遠處的燈塔熄了燈。白鷺停在淺灘上，影子隨著水紋慢慢變長。"};
constexpr Passage english{
    "At low tide", "Before sunrise the sea breeze turned a page in my notebook. We followed the waterline to find the markers we had buried the night before.",
    "At a quarter past six, ", "the last mist lifted from the rocks to reveal a strip of silver sand.",
    "“Listen to the waves between the rocks.”",
    "On the way back, the lighthouse went dark. An egret stood in the shallows, its shadow stretching across the ripples."};
constexpr Passage japanese{
    "干潟の朝", "夜が明ける前、潮風がノートのページをめくった。私たちは波打ち際を歩き、昨夜埋めた目印を探した。",
    "六時十五分、", "岩を覆っていた霧が晴れ、銀色の砂浜が少しだけ姿を見せた。", "「ほら、岩の間で波の音がする。」",
    "帰り道、遠くの灯台の明かりが消えた。浅瀬にたたずむ白鷺の影が、さざ波の上にゆっくりと伸びていった。"};

const Passage& passage(std::string locale) {
    for (char& c : locale) c = (char)std::tolower((unsigned char)c);
    if (locale.rfind("en", 0) == 0) return english;
    if (locale.rfind("ja", 0) == 0) return japanese;
    if (locale.find("hant") != std::string::npos || locale.find("tw") != std::string::npos ||
        locale.find("hk") != std::string::npos) return traditional;
    return simplified;
}

Document sampleDocument(const Passage& source, bool bilingual) {
    Document doc;
    auto append = [&](int part, int side, const Passage& p) {
        Block b;
        if (bilingual) {
            b.pairId = part + 1;
            b.pairSide = (int8_t)side;
        }
        if (part == 0) {
            b.kind = BlockKind::Heading;
            b.level = 2;
        } else if (part == 4) {
            b.kind = BlockKind::Blockquote;
            b.quoteDepth = 1;
        }
        if (part == 2) {
            b.runs.push_back({InlineKind::Strong, p[2]});
            b.runs.push_back({InlineKind::Emphasis, p[3]});
        } else {
            b.runs.push_back({InlineKind::Text, p[part]});
        }
        doc.blocks.push_back(std::move(b));
    };
    for (int part : {0, 1, 2, 4, 5}) {
        append(part, 0, source);
        if (bilingual) append(part, 1, &source == &english ? simplified : english);
    }
    return doc;
}

bool openBuiltin(FontFace& face, const char* latin, int ordering = FZ_ADOBE_GB) {
    std::unique_ptr<fz_context, decltype(&fz_drop_context)> ctx(
        fz_new_context(nullptr, nullptr, 0), fz_drop_context);
    if (!ctx) return false;
    int len = 0, index = 0;
    const auto* data = latin ? fz_lookup_base14_font(ctx.get(), latin, &len)
                             : fz_lookup_cjk_font(ctx.get(), ordering, &len, &index);
    return data && len > 0 && face.openFromMemory(data, (size_t)len, index);
}

bool textSample(Options& opts, const char* locale, Bitmap8* bitmap) {
    NullLogger log;
    prepareTextOptions(opts, &log);
    const auto& source = passage(locale ? locale : "");
    auto doc = sampleDocument(source, opts.bilingual);
    if (opts.zhConvert != ZhConvert::None) convertDocumentZh(&doc, opts.zhConvert);

    auto bytes = loadFontBytes(opts, &log);
    FontFace regular, bold, mono, sans, kai, fallback;
    FontSet fonts;
    auto open = [](FontFace& face, FontBytes data) -> FontFace* {
        return data && face.openFromMemory(std::move(data)) ? &face : nullptr;
    };
    fonts.regular = open(regular, bytes.regular);
    fonts.bold = open(bold, bytes.bold);
    fonts.mono = open(mono, bytes.mono);
    fonts.sans = open(sans, bytes.sans);
    fonts.kai = open(kai, bytes.kai);
    fonts.fallback = open(fallback, bytes.fallback);
    if (!fonts.regular) {
        if (!openBuiltin(regular, "Times-Roman")) return false;
        fonts.regular = &regular;
    }
    if (!fonts.fallback) {
        const int region = &source == &japanese ? FZ_ADOBE_JAPAN :
                           &source == &traditional ? FZ_ADOBE_CNS : FZ_ADOBE_GB;
        if (openBuiltin(fallback, nullptr, region)) fonts.fallback = &fallback;
    }
    LayoutResult layout;
#if DOCUCRAFT_HAS_VERTICAL_LAYOUT
    if (opts.orientation == Orientation::VerticalRtl)
        layout = VerticalLayout(opts, fonts, &log).run(doc);
    else
#endif
        layout = HorizontalLayout(opts, fonts, &log).run(doc);
    if (layout.pages.empty()) return false;
    PageRaster renderer(opts, fonts, &log);
    const int pages = (int)layout.pages.size();
    if (!renderer.render(layout.pages.front(), bitmap, nullptr, pages)) return false;
    if (!opts.splitLandscape) return true;
    // Book spread: the sheet of the first two leaves.
    Bitmap8 right;
    const bool second = pages > 1 && renderer.render(layout.pages[1], &right, nullptr, pages);
    *bitmap = joinSpreadLeaves(bitmap, second ? &right : nullptr, opts);
    return true;
}

void fill(Bitmap8& bm, ImageRect box, uint8_t shade) {
    for (int y = box.y0; y < box.y1; ++y)
        std::fill_n(bm.pixels.data() + (size_t)y * bm.width + box.x0, box.x1 - box.x0, shade);
}

// Reuse the glyph rasterizer for the body, table and small footnote.
void caption(Bitmap8& bm, FontFace& face, const char* text, int x, int y, int size, int gray) {
    const auto strip = renderFooterStrip(text, size, false, &face, nullptr);
    for (const auto& g : strip.glyphs) {
        for (int row = 0; row < g.height; ++row) {
            const int dy = y - g.bearingTop + row;
            if (dy < 0 || dy >= bm.height) continue;
            for (int col = 0; col < g.width; ++col) {
                const int dx = x + g.bearingLeft + col;
                if (dx < 0 || dx >= bm.width) continue;
                auto& pixel = bm.pixels[(size_t)dy * bm.width + dx];
                const int coverage = g.pixels[(size_t)row * g.width + col];
                pixel = (uint8_t)((pixel * (255 - coverage) + gray * coverage) / 255);
            }
        }
        x += g.advance;
    }
}

bool pdfSample(const Options& opts, int w, int h, Bitmap8* bitmap) {
    FontFace face;
    if (!openBuiltin(face, "Helvetica")) return false;
    const int left = w / 12, right = w * 11 / 12;
    auto base = paper(w, h);
    fill(base, {left, h / 2, w * 11 / 24, h * 3 / 4}, 215);
    const ImageRect art{w * 13 / 24, h / 2, right, h * 3 / 4};
    PdfBaseLayer layer{&base, {art}};
    for (int y = art.y0; y < art.y1; ++y) {
        for (int x = art.x0; x < art.x1; ++x) {
            const double u = double(x - art.x0) / (art.x1 - art.x0);
            const double v = double(y - art.y0) / (art.y1 - art.y0);
            int shade = (int)(100 + 145 * v);
            if (std::hypot(u - 0.7, v - 0.3) < 0.14) shade = 248;
            if (v > 0.46 + 0.13 * std::sin(7 * u)) shade = (int)(82 + 88 * u);
            if (v > 0.68 + 0.12 * std::sin(5 * u + 2)) shade = (int)(28 + 62 * (1 - u));
            base.pixels[(size_t)y * w + x] = (uint8_t)shade;
        }
    }
    *bitmap = base;
    auto& ink = *bitmap;
    int em = std::max(1, std::min(w / 24, h / 26));
    caption(ink, face, "Coastal field notes", left, h / 10, em * 3 / 2, 50);
    caption(ink, face, "The tide turns as the fog lifts.", left, h / 6, em, 82);
    const int top = h / 4, bottom = h * 2 / 5;
    for (int y : {top, (top + bottom) / 2, bottom})
        fill(ink, {left, y, right, y + 1}, 110);
    for (int x : {left, w / 2, right})
        fill(ink, {x, top, x + 1, bottom}, 110);
    caption(ink, face, "Station", w / 9, h * 3 / 10, em, 60);
    caption(ink, face, "Low tide", w * 5 / 9, h * 3 / 10, em, 60);
    caption(ink, face, "North Bay", w / 9, h * 3 / 8, em, 100);
    caption(ink, face, "06:15", w * 5 / 9, h * 3 / 8, em, 100);
    fill(ink, {left, h * 13 / 16, right, h * 7 / 8}, 235);
    caption(ink, face, "1. Local time, measured at the pier.", left, h * 15 / 16,
            std::max(1, em * 2 / 3), 110);
    processPdfBitmap(bitmap, pdfBitmapOptions(opts), nullptr, &layer);
    applyNightInvert(ink.pixels.data(), w, h, opts.whiteText);
    return true;
}
#endif

#if DOCUCRAFT_HAS_COMIC && DOCUCRAFT_HAS_DITHER
// One cover, two independent pages and one continuous panorama. Screens,
// gradients and line art stay in the same source pixels across settings.
Bitmap8 comicPage(int number) {
    const int w = number == 3 ? 960 : 480, h = 640;
    auto page = paper(w, h);
    const int horizon = number == 0 ? 430 : 350;
    const int sun = number == 1 ? 120 : w - 132;
    for (int x = 20; x < w - 20; ++x) {
        const int ridge = horizon - 65 + (int)(35 * std::sin(x / 52.0) + 16 * std::sin(x / 17.0));
        for (int y = 20; y < h - 20; ++y) {
            int shade = 85 + (y - 20) * 160 / horizon;
            if ((x - sun) * (x - sun) + (y - 175) * (y - 175) < 68 * 68) shade = 255;
            if (y >= ridge) shade = (x % 7 - 3) * (x % 7 - 3) + (y % 7 - 3) * (y % 7 - 3) < 6 ? 20 : 196;
            if (y > horizon) {
                shade = 210 - (y - horizon) / 2;
                if (std::abs(x - sun) < (y % 13) * 6 && y % 9 < 4) shade = 255;
                if ((x + y * 11) % 87 < 25 && y % 11 < 2) shade = 35;
            }
            if (x < 24 || x >= w - 24 || y < 24 || y >= h - 24) shade = 0;
            if (number == 1 || number == 2) {
                const int cut = number == 1 ? 390 + x / 5 : 450 - x / 5;
                if (std::abs(y - cut) < 13) shade = std::abs(y - cut) < 9 ? 255 : 0;
            }
            page.pixels[(size_t)y * w + x] = (uint8_t)shade;
        }
    }
#if DOCUCRAFT_HAS_TEXT_MODE
    FontFace face;
    if (number == 0 && openBuiltin(face, "Helvetica-Bold"))
        caption(page, face, "LOW TIDE", 54, 320, 76, 12);
#endif
    return page;
}
#endif

}  // namespace

ink_status_t renderSample(SampleKind kind, const char* json, const char* locale, int index,
                          int width, int height, uint8_t* gray, size_t stride, int* pageCount) try {
    if (!gray || !validSize(width, height) || stride < (size_t)width ||
        stride > SIZE_MAX / (size_t)height || (kind == SampleKind::Comic && !pageCount))
        return INK_ERR_INVALID_OPTIONS;
    // A sample can be requested from a conversion callback. It has no job.
    CancelScope standalone(CancelRegistry::Token{});
    Options opts;
    opts.pageWidth = width;
    opts.pageHeight = height;
    opts.marginTop = opts.marginBottom = opts.marginLeft = opts.marginRight = 0;
    std::string error;
    if (!parseOptions(json ? json : "", &opts, &error)) return INK_ERR_INVALID_OPTIONS;
    Bitmap8 image;
    switch (kind) {
#if DOCUCRAFT_HAS_TEXT_MODE
    case SampleKind::Text:
        if (!validSize(opts.pageWidth, opts.pageHeight) || opts.fontSize <= 0 ||
            opts.fontSize > std::max(opts.pageWidth, opts.pageHeight) || opts.lineHeightMul <= 0 ||
            opts.marginLeft >= opts.pageWidth - opts.marginRight ||
            opts.marginTop >= opts.pageHeight - opts.marginBottom) return INK_ERR_INVALID_OPTIONS;
        if (!textSample(opts, locale, &image)) return INK_ERR_RENDER;
        break;
    case SampleKind::PdfTone:
        if (opts.splitLandscape) {
            // Book spread: the sample page on both halves of the sheet.
            Bitmap8 left, right;
            const int leafW = std::max(1, (int)std::lround(width * 100.0 / (200 + opts.spreadGap)));
            if (!pdfSample(opts, leafW, height, &left) || !pdfSample(opts, leafW, height, &right))
                return INK_ERR_RENDER;
            Options sheet;
            sheet.spreadGap = opts.spreadGap;
            sheet.spreadLeftOnTop = opts.spreadLeftOnTop;
            sheet.pageWidth = leafW;
            sheet.pageHeight = height;
            image = joinSpreadLeaves(&left, &right, sheet);
        } else if (!pdfSample(opts, width, height, &image)) {
            return INK_ERR_RENDER;
        }
        break;
#endif
#if DOCUCRAFT_HAS_COMIC && DOCUCRAFT_HAS_DITHER
    case SampleKind::Comic: {
        if (!ComicSheets::validOptions(opts)) return INK_ERR_INVALID_OPTIONS;
        int count = 0;
        ComicSheets sheets(opts, [&](Bitmap8 sheet) {
            if (index == count++) image = std::move(sheet);
            return true;
        });
        for (int i = 0; i < 4; ++i)
            if (!sheets.placePage(comicPage(i))) return INK_ERR_RENDER;
        if (!sheets.flushPending()) return INK_ERR_RENDER;
        *pageCount = count;
        if (index < 0 || index >= count) return INK_ERR_INVALID_OPTIONS;
        break;
    }
#endif
    default:
        return INK_ERR_INVALID_OPTIONS;
    }
    if (image.width != width || image.height != height) {
        Bitmap8 fitted;
        scaleToFit(image, width, height, &fitted);
        image = std::move(fitted);
    }
    for (int y = 0; y < height; ++y)
        std::memcpy(gray + (size_t)y * stride, image.pixels.data() + (size_t)y * width, width);
    return INK_OK;
} catch (const std::exception&) {
    return INK_ERR_RENDER;
}
}  // namespace docucraft
