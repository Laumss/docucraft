#include "parser/bilingual_parser.h"
#include "parser/bilingual_inline.h"
#include "source_export.h"
#include "parser/md_parser.h"
#include "parser/html_to_doc.h"
#if DOCUCRAFT_TEST_EPUB
#include "docucraft/api.h"
#include "parser/epub_parser.h"
#include "util/zip_writer.h"
#endif
#include "layout/horizontal_layout.h"
#include "layout/display_math.h"
#include "layout/vertical_layout.h"
#include "encode/jpeg.h"
#include "render/font_face.h"

#include <mupdf/fitz.h>
#include <nlohmann/json.hpp>

#include <algorithm>
#include <cassert>
#include <chrono>
#include <cmath>
#include <filesystem>
#include <fstream>

using namespace docucraft;
using nlohmann::json;
namespace fs = std::filesystem;

namespace {
struct Files {
    fs::path dir = fs::temp_directory_path() /
        ("docucraft-pairs-" + std::to_string(std::chrono::steady_clock::now().time_since_epoch().count()));
    Files() { assert(fs::create_directory(dir)); }
    ~Files() { fs::remove_all(dir); }
    json save(const Document& doc) const {
        assert(writeSourceExport(doc, "pdf", dir, nullptr));
        return json::parse(std::ifstream(dir / "source.json"));
    }
};

void formulaMetadata(const Files& files) {
    Document doc;
    for (int i = 0; i < 3; ++i) {
        auto& image = doc.images.emplace_back();
        image.width = 24;
        image.height = 16;
        image.formula = i != 2;
        if (i == 0) image.formulaText = "E = mc²";
        image.altText = "Figure";
        Bitmap8 gray{24, 16, std::vector<uint8_t>(384, 120)};
        assert(encodeJpegGray(gray, 90, &image.rawBytes));
        auto& b = doc.blocks.emplace_back();
        b.kind = BlockKind::Image;
        b.imageIndex = i;
    }
    auto root = files.save(doc);
    const auto& blocks = root.at("blocks");
    assert(blocks[0].value("formula", false) && blocks[0].at("formulaText") == "E = mc²");
    assert(blocks[1].value("formula", false) && !blocks[1].contains("formulaText"));
    assert(!blocks[2].contains("formula") && !blocks[2].contains("formulaText"));
    Document back;
    assert(parseBilingualText(root.dump(), files.dir, &back, nullptr));
    assert(back.images.size() == 3 && back.images[0].formulaText == "E = mc²");
    assert(back.images[0].formula && back.images[1].formula && !back.images[2].formula);
}

void completeSourceRanges(const Files& files) {
    Document doc;
    for (int i = 0; i < 450; ++i) {
        const int level = i == 0 || i == 449 ? 1 : i >= 425 ? (i < 430 ? 3 : i == 430 ? 4 : 5) : 2;
        const std::string name = "Heading " + std::to_string(1000 + i);
        const int page = i / 8;
        doc.importedOutline.push_back({name, level, page, 0.f});
        Block b;
        b.kind = BlockKind::Heading;
        b.sourceSpineIndex = page;
        b.level = level;
        b.runs.push_back({InlineKind::Strong, name});
        doc.blocks.push_back(b);
        b.kind = BlockKind::Paragraph;
        b.runs = {{InlineKind::Text, "Body " + std::to_string(i)}};
        doc.blocks.push_back(b);
    }
    for (bool bookmarks : {true, false}) {
        if (!bookmarks) doc.importedOutline.clear();
        const auto j = files.save(doc);
        const auto& secs = j.at("sections");
        assert(secs.size() == 450);
        assert(secs[0]["lastBlock"] == 897 && secs[0]["lastPage"] == 56);
        assert(secs[0]["chars"] == (int)j.at("chars") - 20);
        assert(secs[0]["title"] == "Heading 1000");
        for (int i = 0; i < 450; ++i) {
            int end = i + 1;
            int level = doc.blocks[i * 2].level;
            while (end < 450 && doc.blocks[end * 2].level > level) ++end;
            assert(secs[i].at("level") == level && secs[i].at("firstBlock") == i * 2);
            assert(secs[i].at("lastBlock") == end * 2 - 1);
            assert(j["blocks"][2 * i + 1].at("section") == i);
        }
    }
    doc.blocks.resize(3);
    doc.blocks[0].anchorIds = {"top"};
    doc.blocks[2].anchorIds = {"inside"};
    for (auto& b : doc.blocks) b.sourcePath = "a.xhtml";
    doc.epubToc = {{"A", 1, "a.xhtml", "top", 0}, {"A.1", 2, "a.xhtml", "top", 0},
                   {"Deep", 8, "a.xhtml", "inside", 0}};
    auto indexes = files.save(doc).at("sections");
    assert(indexes.size() == 3 && indexes[2]["level"] == 8);
    assert(indexes[1]["firstBlock"] == 0 && indexes[1]["lastBlock"] == 2);
    assert(indexes[2]["firstBlock"] == 2);
}

void inlineRoundTrip(const Files& files) {
    Document original;
    Block b;
    b.runs = {{InlineKind::Strong, "B"}, {InlineKind::Emphasis, "I"},
              {InlineKind::Text, " 2*3 **raw** `raw` [label](url) \\ "},
              {InlineKind::Code, "a**b + `"}, {InlineKind::LineBreak, ""},
              {InlineKind::Text, "site"}, {InlineKind::Strong, "bold]"}};
    b.runs[5].linkTarget = "https://example.org";
    b.runs[6].linkTarget = "https://example.org/a_(b)";
    original.blocks.push_back(b);
    Block table;
    table.kind = BlockKind::Table;
    table.rows = {{{TableCell{b.runs}}}};
    table.rows.front().cells.front().align = TableAlign::Right;
    original.blocks.push_back(table);
    Block list;
    list.kind = BlockKind::UnorderedItem;
    list.runs = {{InlineKind::Text, "• "}, {InlineKind::Strong, "salt"}};
    original.blocks.push_back(list);
    Block code;
    code.kind = BlockKind::CodeBlock;
    code.runs = {{InlineKind::Code, "**not italic** `x`"}};
    original.blocks.push_back(code);
    auto j = files.save(original);
    auto& blocks = j["blocks"];
    auto text = blocks[0]["text"].get<std::string>();
    assert(text.find("**B**") != std::string::npos && text.find("*I*") != std::string::npos);
    assert(text.find("[site](https://example.org)") != std::string::npos);
    assert(blocks[0].at("chars") == (int)runsPlainText(b.runs).size());
    assert(blocks[1]["rows"][0][0] == text);
    assert(blocks[2]["marker"] == "• " && blocks[2]["text"] == "**salt**");
    assert(blocks[3]["text"] == code.runs.front().text);
    blocks[0]["dst"] = "**译文** *强调* `i*j` [站点](target)";
    blocks[1]["rowsDst"] = json::array({json::array({"**表格**"})});
    blocks.push_back({{"kind","p"},{"src","**unfinished"},{"dst","open `code"}});
    Document doc;
    assert(parseBilingualText(j.dump(), files.dir, &doc, nullptr));
    auto check = [&](const auto& actual) {
        assert(actual.size() == b.runs.size());
        for (size_t i = 0; i < actual.size(); ++i) {
            assert(actual[i].kind == b.runs[i].kind && actual[i].text == b.runs[i].text);
            assert(actual[i].linkTarget == b.runs[i].linkTarget);
        }
    };
    check(doc.blocks.at(0).runs);
    const auto& translated = doc.blocks.at(1).runs;
    assert(translated.size() == 7 && translated[0].kind == InlineKind::Strong);
    assert(translated[2].kind == InlineKind::Emphasis && translated[4].kind == InlineKind::Code);
    assert(translated.back().linkTarget == "target");
    check(doc.blocks.at(2).rows.at(0).cells.at(0).runs);
    assert(doc.blocks[2].rows[0].cells[0].align == TableAlign::Right);
    assert(doc.blocks[2].rowsDst[0].cells[0].align == TableAlign::Right);
    assert(doc.blocks[2].rowsDst[0].cells[0].runs[0].kind == InlineKind::Strong);
    assert(doc.blocks.at(3).runs.back().kind == InlineKind::Strong);
    assert(doc.blocks.at(5).runs[0].text == code.runs[0].text);
    assert(doc.blocks.at(6).runs[0].kind == InlineKind::Text && doc.blocks[6].runs[0].text == "**unfinished");
    assert(doc.blocks.at(7).runs[0].text == "open `code");
}

struct Recorder : Logger {
    std::string messages;
    void log(LogLevel, const char*, const char* message) override { messages += message; }
};

Block grid(int columns, int rows = 2) {
    Block table;
    table.kind = BlockKind::Table;
    for (int r = 0; r < rows; ++r) {
        auto& left = table.rows.emplace_back();
        auto& right = table.rowsDst.emplace_back();
        for (int c = 0; c < columns; ++c) {
            auto id = std::to_string(r) + "-" + std::to_string(c);
            left.cells.push_back({{{InlineKind::Text, "L" + id}}});
            right.cells.push_back({{{InlineKind::Text, "R" + id}}});
        }
    }
    return table;
}

void markdownTables(Options opts, FontSet fonts, Recorder& log) {
    Document mdTable;
    std::string tableText = "|Stage|Time|Count|Days|Notes|\n|:---:|:---|---:|---:|---|\n";
    for (int i = 0; i < 20; ++i)
        tableText += "|A|2025.01.22|789|4|one two three|\n";
    assert(parseMarkdownFromString(tableText, &mdTable));
    auto tableOpts = opts;
    tableOpts.bilingual = false;
    tableOpts.pageHeight = 390;
    auto pages = HorizontalLayout(tableOpts, fonts, &log).run(mdTable).pages;
    assert(pages.size() > 1);
    for (const auto& page : pages) {
        assert(page.rects.size() >= 10 && page.textSpans.size() == page.rects.size());
        assert(page.textSpans[0].utf8 == "Stage");
        assert(page.rects[0].w < 4 * opts.fontSize);
        for (size_t j = 0; j < page.rects.size(); ++j) {
            const auto& box = page.rects[j];
            const auto& span = page.textSpans[j];
            float first = box.x + box.w, last = box.x;
            for (const auto& glyph : page.glyphs) {
                if (glyph.y != span.baseline || glyph.x < box.x || glyph.x >= box.x + box.w) continue;
                first = std::min(first, glyph.x);
                last = std::max(last, glyph.x + glyph.advance);
            }
            assert(std::abs(first - span.x) < .01f && last > first);
            float left = first - box.x, right = box.x + box.w - last;
            if (j % 5 == 0) assert(std::abs(left - right) < .01f);
            if (j % 5 == 2 || j % 5 == 3) assert(std::abs(right - (page.textSpans[1].x - page.rects[1].x)) < .01f);
        }
    }
    mdTable.blocks.front().rows.resize(4);
    Document consecutive = mdTable;
    consecutive.blocks.push_back(mdTable.blocks.front());
    float firstRows = 0;
    for (int row = 0; row < 4; ++row) firstRows += pages[0].rects.at(row * 5).h;
    tableOpts.pageHeight = int(96 + firstRows + opts.fontSize * .45 + pages[0].rects[0].h + 5);
    const auto two = HorizontalLayout(tableOpts, fonts, &log).run(consecutive);
    assert(two.pages.size() == 2 && two.pages[0].rects.size() == 20 && two.pages[1].rects.size() == 20);
    Document section;
    assert(parseMarkdownFromString("### Summary\n", &section));
    mdTable.blocks.push_back(section.blocks.front());
    auto& image = mdTable.images.emplace_back();
    image.width = 1920;
    image.height = 480;
    auto& chart = mdTable.blocks.emplace_back();
    chart.kind = BlockKind::Image;
    chart.imageIndex = 0;
    tableOpts.pageHeight = 420;
    const auto report = HorizontalLayout(tableOpts, fonts, &log).run(mdTable);
    assert(report.pages.size() == 2 && report.pages[0].rects.size() == 20);
    assert(report.headings.at(0).pageIndex0 == 1 && report.pages[1].images.size() == 1);
    assert(report.blockPageIndex.at(1) == report.blockPageIndex.at(2));

    fz_context* ctx = fz_new_context(nullptr, nullptr, 0);
    assert(ctx);
    int size = 0, index = 0;
    const auto* bytes = fz_lookup_cjk_font(ctx, FZ_ADOBE_GB, &size, &index);
    FontFace cjk;
    assert(bytes && cjk.openFromMemory(bytes, size, index));
    fz_drop_context(ctx);
    fonts.regular = &cjk;
    tableOpts.pageWidth = 286;
    Document chinese;
    assert(parseMarkdownFromString("|说明|\n|---|\n|整理阅读材料，检查章节顺序|\n|请确认所有内容无误|\n", &chinese));
    const auto result = HorizontalLayout(tableOpts, fonts, &log).run(chinese);
    const auto& spans = result.pages.at(0).textSpans;
    assert(spans.size() == 5 && spans[1].utf8 == "整理阅读材料，" && spans[2].utf8 == "检查章节顺序");
    assert(spans[3].utf8 + spans[4].utf8 == "请确认所有内容无误" && spans[4].utf8.size() >= 6);
}

void bilingualGrid() {
    fz_context* ctx = fz_new_context(nullptr, nullptr, 0);
    assert(ctx);
    int size = 0;
    const auto* bytes = fz_lookup_base14_font(ctx, "Helvetica", &size);
    FontFace face;
    assert(bytes && face.openFromMemory(bytes, size));
    fz_drop_context(ctx);
    FontSet fonts;
    fonts.regular = &face;
    Options opts;
    opts.bilingual = true;
    opts.bilingualLayout = "columns";
    opts.pageWidth = 960;
    opts.pageHeight = 720;
    opts.fontSize = 20;
    opts.marginTop = opts.marginBottom = opts.marginLeft = opts.marginRight = 48;
    Recorder log;
    markdownTables(opts, fonts, log);
    Document doc;
    doc.blocks.push_back(grid(2));
    doc.blocks[0].rowsDst[0].cells[0].runs[0].text += " translation wrapping over at least two lines";
    const auto result = HorizontalLayout(opts, fonts, &log).run(doc);
    assert(result.pages.size() == 1 && result.pages[0].rects.size() == 8);
    const auto& rects = result.pages[0].rects;
    assert(rects[0].y == rects[2].y && rects[0].h == rects[2].h);
    assert(rects[1].x + rects[1].w < opts.pageWidth / 2 && rects[2].x > opts.pageWidth / 2);
    assert(rects[4].y == rects[6].y && rects[4].y > rects[0].y);
    doc.blocks[0] = grid(2, 40);
    auto many = HorizontalLayout(opts, fonts, &log).run(doc);
    assert(many.pages.size() >= 3);
    int count = 0;
    for (const auto& page : many.pages) {
        assert(page.textSpans.size() % 4 == 0);
        for (size_t k = 0; k < page.textSpans.size(); k += 4, ++count) {
            const auto& l = page.textSpans[k];
            const auto& r = page.textSpans[k+2];
            assert(l.utf8 == "L" + std::to_string(count) + "-0");
            assert(r.utf8 == "R" + std::to_string(count) + "-0" && l.y == r.y);
        }
    }
    assert(count == 40);
    doc.blocks[0] = grid(10);
    auto wide = HorizontalLayout(opts, fonts, &log).run(doc);
    assert(!wide.pages.empty() && log.messages.find("stacked") != std::string::npos);
    assert(wide.pages.front().rects.at(20).y > wide.pages.front().rects.at(0).y);
    Document equation;
    assert(parseMarkdownFromString(R"($$\frac{a^2}{\frac{b}{c}}$$)", &equation));
    auto checkFormula = [](const LayoutResult& layout) {
        assert(layout.pages.size() == 1);
        const auto& page = layout.pages[0];
        assert(page.hRules.size() == 2);
        float y[3]{};
        for (const auto& g : page.glyphs) {
            if (g.sourceUtf8 == "a") y[0] = g.y;
            if (g.sourceUtf8 == "b") y[1] = g.y;
            if (g.sourceUtf8 == "c") y[2] = g.y;
            assert(!g.rotated);
        }
        assert(y[0] > 0 && y[0] < y[1] && y[1] < y[2]);
        for (const auto& row : page.hRules)
            assert(row.xStart < row.xEnd && row.y > y[0] && row.y < y[2]);
    };
    checkFormula(HorizontalLayout(opts, fonts, &log).run(equation));
#if DOCUCRAFT_TEST_VERTICAL
    opts.orientation = Orientation::VerticalRtl;
    checkFormula(VerticalLayout(opts, fonts, &log).run(equation));
    opts.orientation = Orientation::HorizontalLtr;
#endif
    Document scripted;
    assert(parseMarkdownFromString(R"($$x^{\frac{1}{2}}+y_{\frac{a}{b}}=z$$)", &scripted));
    const auto scripts = displayMathBox(scripted.blocks.at(0), fonts, 28, 500, 400);
    assert(scripts.rules.size() == 2);
    assert(scripts.rules[0].y < 0 && scripts.rules[1].y > 0);
    std::string glyphs;
    for (const auto& g : scripts.glyphs) {
        glyphs += g.sourceUtf8;
        if (g.sourceUtf8 == "1" || g.sourceUtf8 == "2") assert(g.y < 0);
        if (g.sourceUtf8 == "a" || g.sourceUtf8 == "b") assert(g.y > 0);
    }
    assert(glyphs == "x12+yab=z");
    const auto& fallback = scripted.blocks.at(0).runs;
    assert(fallback.size() == 5 && fallback[1].kind == InlineKind::Superscript &&
           fallback[1].text == "1⁄2" && fallback[3].kind == InlineKind::Subscript &&
           fallback[3].text == "a⁄b");
    Document styled;
    assert(parseMarkdownFromString(R"($$\mathbf{x^{2}}$$

$$\mathit{{y}_{\frac{a}{b}}}+\mathrm{\{z\}}$$)", &styled));
    const auto power = displayMathBox(styled.blocks.at(0), fonts, 28, 500, 400);
    assert(power.glyphs.size() == 2 && power.glyphs[0].sourceUtf8 == "x" &&
           power.glyphs[0].syntheticBold && power.glyphs[1].sourceUtf8 == "2" &&
           power.glyphs[1].y < power.glyphs[0].y);
    const auto wrapped = displayMathBox(styled.blocks.at(1), fonts, 28, 500, 400);
    glyphs.clear();
    for (const auto& g : wrapped.glyphs) glyphs += g.sourceUtf8;
    assert(glyphs == "yab+{z}" && wrapped.glyphs[0].oblique);
    assert(wrapped.rules.size() == 1 && wrapped.rules[0].y > 0);
    Document sentence;
    sentence.images.push_back({{}, 18, 14});
    Block word;
    word.runs = {{InlineKind::Text, "Go"}};
    Block icon;
    icon.kind = BlockKind::Image;
    icon.imageIndex = 0;
    icon.imageInline = icon.inlineWithPrevious = icon.inlineWithNext = true;
    sentence.blocks = {word, icon, word};
    opts.bilingual = false;
    auto inlineLayout = HorizontalLayout(opts, fonts, &log).run(sentence);
    const auto& page = inlineLayout.pages.at(0);
    assert(page.images.size() == 1 && page.lines.size() == 1 && page.glyphs.size() == 4);
    assert(page.glyphs[0].x < page.images[0].x && page.images[0].x < page.glyphs[2].x);
    assert(page.glyphs[0].y == page.glyphs[2].y && page.images[0].h <= opts.fontSize);
    assert(inlineLayout.blockPageIndex.size() == 3);

}
void linkedMath(const Files& files) {
    auto check = [&](const Document& source, const std::string& expected) {
        const auto j = files.save(source);
        assert(j.at("blocks").size() == 1 && j["blocks"][0].at("text") == expected);
        Document restored;
        assert(parseBilingualText(j.dump(), files.dir, &restored, nullptr));
        for (const Document* doc : {&source, static_cast<const Document*>(&restored)}) {
            const auto& runs = doc->blocks.at(0).runs;
            assert(runsPlainText(runs) == "x2 and see z3");
            for (const auto& run : runs) {
                if (run.text == "x" || run.text == "2") assert(run.linkTarget == "first");
                if (run.text == "z" || run.text == "3") assert(run.linkTarget == "second");
            }
        }
    };
    Document md;
    const std::string markup = R"([$x^2$](first) and [see \(z_3\)](second))";
    assert(parseMarkdownFromString(markup, &md));
    check(md, markup);
    std::vector<InlineRun> labels;
    decodeBilingualRuns(R"([\(G[t](v)\)](one) [`y](z)`](two) [\$q\](r)](three))", labels);
    assert(labels.size() == 5 && labels[0].mathSource == R"(\(G[t](v)\))" &&
           labels[0].linkTarget == "one");
    assert(labels[2].kind == InlineKind::Code && labels[2].text == "y](z)" &&
           labels[2].linkTarget == "two");
    assert(labels[4].text == "$q](r)" && labels[4].linkTarget == "three");
#if DOCUCRAFT_TEST_HTML
    HtmlToDocContext ctx;
    ctx.path = "page.xhtml";
    Document html;
    appendHtmlToDocument(R"(<html><body><p><a href="first"><math><msup><mi>x</mi><mn>2</mn></msup></math></a> and <a href="second">see \(z_3\)</a></p></body></html>)",
                         ctx, &html);
    check(html, R"([$x^{2}$](first) and [see \(z_3\)](second))");
    Document function;
    appendHtmlToDocument(R"(<html><body><p><a href="target">$F[f](x)$</a></p></body></html>)",
                         ctx, &function);
    const auto json = files.save(function);
    assert(json.at("blocks").at(0).at("text") == "[$F[f](x)$](target)");
    Document back;
    assert(parseBilingualText(json.dump(), files.dir, &back, nullptr));
    const auto& runs = back.blocks.at(0).runs;
    assert(runs.size() == 1 && runs.front().mathSource == "$F[f](x)$" &&
           runs.front().linkTarget == "target" && runs.front().text == "F[f](x)");
#endif
}

void flowMath(const Files& files) {
    Document md;
    const std::string tex = R"(\frac{a_1}{\sqrt{b}})";
    assert(parseMarkdownFromString(R"(Price $5 and $10. Inline $x^2+y_i$ and \(a+b\). `$x$` [site](https://example.org)

$$
\frac{a_1}{\sqrt{b}}
$$

\[
x^2 = 4
\]

$$ never closed

Keep this paragraph.
)", &md));
    const auto j = files.save(md);
    const auto& blocks = j.at("blocks");
    const auto p = blocks[0]["text"].get<std::string>();
    assert(p.find("$x^2+y_i$") != std::string::npos && p.find(R"(\(a+b\))") != std::string::npos);
    assert(p.find("[site](https://example.org)") != std::string::npos);
    assert(blocks[1]["kind"] == "math" && blocks[1]["text"] == tex);
    assert(blocks[2]["kind"] == "math" && blocks[2]["text"] == "x^2 = 4");
    assert(blocks[3]["kind"] == "p" && blocks[4]["text"] == "Keep this paragraph.");
    Document restored;
    assert(parseBilingualText(j.dump(), files.dir, &restored, nullptr));
    const auto text = runsPlainText(restored.blocks[0].runs);
    assert(text.find("Price $5 and $10") != std::string::npos && text.find("$x$") != std::string::npos);
    assert(runsPlainText(restored.blocks.at(2).runs).find("√") != std::string::npos);
    assert(runsPlainText(restored.blocks.at(2).runs) == runsPlainText(md.blocks[1].runs));
    assert(std::any_of(restored.blocks[0].runs.begin(), restored.blocks[0].runs.end(),
                       [](const auto& r) { return r.kind == InlineKind::Superscript && r.text == "2"; }));
#if DOCUCRAFT_TEST_HTML
    Document epub;
    HtmlToDocContext ctx;
    ctx.path = "page.xhtml";
    Document alternatives;
    appendHtmlToDocument(R"(<html><body>
        <math display="block" alttext="a fraction"><semantics>
          <mfrac><mi>a</mi><mi>b</mi></mfrac>
          <annotation encoding="application/x-tex">\frac{n}{d}</annotation>
        </semantics></math>
        <math display="block" alttext="also a fraction"><mfrac><mi>p</mi><mi>q</mi></mfrac></math>
        <math display="block" alttext="r+s"/>
        </body></html>)", ctx, &alternatives);
    const auto math = files.save(alternatives).at("blocks");
    assert(math.size() == 3 && math[0].at("text") == R"(\frac{n}{d})" &&
           math[1].at("text") == R"(\frac{p}{q})" && math[2].at("text") == "r+s");
    ctx.readImage = [](const std::string&, std::vector<uint8_t>* data) {
        Bitmap8 gray{36, 24, std::vector<uint8_t>(864, 128)};
        return encodeJpegGray(gray, 90, data);
    };
    appendHtmlToDocument(R"(<html><body>
        <p>Inline <math><msup><mi>x</mi><mn>2</mn></msup></math> end.</p>
        <math display="block"><semantics><mrow><mi>a</mi></mrow>
          <annotation encoding="application/x-tex">\frac{a}{b}</annotation></semantics></math>
        <p><m:math display="block"><m:mfrac><m:mi>n</m:mi><m:msqrt><m:mi>x</m:mi></m:msqrt></m:mfrac></m:math></p>
        <p>Inline \(x+1\) or <code>$5</code>.</p>
        <p><img class="math" alt="x=2" src="one.jpg"/></p>
        <p><img alt="a hill" src="two.jpg"/></p>
        </body></html>)", ctx, &epub);
    const auto html = files.save(epub).at("blocks");
    assert(html[0].at("text").get<std::string>().find("$x^{2}$") != std::string::npos);
    assert(html[1]["kind"] == "math" && html[1]["text"] == R"(\frac{a}{b})");
    assert(html[2]["kind"] == "math" && html[2]["text"] == R"(\frac{n}{\sqrt{x}})");
    assert(html[3].at("text").get<std::string>().find(R"(\(x+1\))") != std::string::npos);
    assert(html[4]["formula"] == true && html[4]["formulaText"] == "x=2");
    assert(!html[5].contains("formula"));
    Document rich;
    appendHtmlToDocument(R"(<html><body>
       <p><span class="katex"><span class="katex-mathml"><math>
       <semantics><mi>x</mi><annotation encoding="application/x-tex">x</annotation></semantics>
       </math></span><span class="katex-html" aria-hidden="true">duplicated</span></span></p>
       <p><img alt="公式示意图" class="formula" src="three.jpg"/></p>
       <p><img alt="$y^2$" src="four.jpg"/></p>
       <p><script type="math/tex; mode=display">x = y</script></p>
       <p><img src="five.jpg" alt="budget $15"/></p>
       </body></html>)", ctx, &rich);
    const auto richJson = files.save(rich).at("blocks");
    assert(richJson.at(0).at("text") == "$x$");
    assert(richJson.at(1).at("formula") == true && !richJson.at(1).contains("formulaText"));
    assert(richJson.at(2).at("formulaText") == "y^2");
    assert(richJson.at(3).at("kind") == "math" && richJson.at(3).at("text") == "x = y");
    assert(!richJson.at(4).contains("formula"));
    auto input = files.dir / "formula.md";
    std::ofstream(input) << "![\\(a+b\\)](img_0.jpg)\n\n![photo](img_1.jpg)\n";
    Document illustrated;
    assert(parseMarkdown(input, &illustrated));
    assert(illustrated.images.size() == 2 && illustrated.images[0].formulaText == "a+b");
    assert(!illustrated.images[1].formula);
#endif
#if DOCUCRAFT_TEST_EPUB
    const auto src = files.dir / "math.epub";
    ZipWriter zip;
    assert(zip.open(src));
    auto add = [&](const char* path, const std::string& xml) {
        assert(zip.addEntry(path, reinterpret_cast<const uint8_t*>(xml.data()), xml.size()));
    };
    add("mimetype", "application/epub+zip");
    add("META-INF/container.xml", R"(<container><rootfiles><rootfile full-path="main.opf"/></rootfiles></container>)");
    add("main.opf", R"(<package><manifest><item id="c" href="chapter.xhtml" media-type="application/xhtml+xml"/>
        </manifest><spine><itemref idref="c"/></spine></package>)");
    add("chapter.xhtml", R"(<html><body><math display="block">
        <mfrac><mi>x</mi><mi>y</mi></mfrac></math></body></html>)");
    assert(zip.close() && epubContainsMath(src));
    assert(ink_extract(src.u8string().c_str(), "{}", files.dir.u8string().c_str(), "epub-math",
                       nullptr, nullptr, nullptr, nullptr) == INK_OK);
    const auto extracted = json::parse(std::ifstream(files.dir / "source.json"));
    assert(extracted["blocks"][0]["kind"] == "math");
    assert(extracted["blocks"][0]["text"] == R"(\frac{x}{y})");
#endif
}
}

int main() {
    Files files;
    linkedMath(files);
    flowMath(files);
    formulaMetadata(files);
    completeSourceRanges(files);
    inlineRoundTrip(files);
    bilingualGrid();
}
