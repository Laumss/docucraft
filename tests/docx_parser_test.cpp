#include "docucraft/api.h"
#include "parser/docx_parser.h"
#include "encode/jpeg.h"
#include "layout/vertical_layout.h"
#include "util/cancel.h"
#include "util/zip_writer.h"

#include <mupdf/fitz.h>
#include <nlohmann/json.hpp>

#include <cassert>
#include <chrono>
#include <cmath>
#include <filesystem>
#include <fstream>
#include <string>
#include <vector>

using namespace docucraft;
namespace fs = std::filesystem;

namespace {
const char* story = R"(<w:document><w:body>
<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>North</w:t></w:r></w:p>
<w:p><w:pPr><w:pStyle w:val="Section"/></w:pPr><w:r><w:t>Route</w:t></w:r></w:p>
<w:p><w:pPr><w:pStyle w:val="Child"/></w:pPr><w:r><w:t>Slope</w:t></w:r></w:p>
<w:p><w:pPr><w:jc w:val="center"/><w:ind w:firstLine="480"/><w:spacing w:before="240" w:after="120"/></w:pPr>
  <w:r><w:rPr><w:b/></w:rPr><w:t>Bold</w:t></w:r>
  <w:r><w:rPr><w:b w:val="0"/><w:i/></w:rPr><w:t>italic</w:t></w:r>
  <w:r><w:rPr><w:rFonts w:ascii="Courier New"/></w:rPr><w:t>mono</w:t></w:r>
  <w:r><w:rPr><w:vertAlign w:val="superscript"/></w:rPr><w:t>2</w:t></w:r>
  <w:r><w:rPr><w:vertAlign w:val="subscript"/></w:rPr><w:t>3</w:t></w:r>
  <w:r><w:tab/><w:br/></w:r>
  <w:hyperlink r:id="url"><w:r><w:t>Map</w:t></w:r></w:hyperlink>
  <w:r><w:footnoteReference w:id="7"/></w:r>
</w:p>
<w:p><w:r><w:t>Again</w:t><w:footnoteReference w:id="7"/></w:r></w:p>
<w:p><w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="5"/></w:numPr></w:pPr><w:r><w:t>First</w:t></w:r></w:p>
<w:p><w:pPr><w:numPr><w:ilvl w:val="1"/><w:numId w:val="5"/></w:numPr></w:pPr><w:r><w:t>Nested</w:t></w:r></w:p>
<w:p><w:pPr><w:numPr><w:numId w:val="5"/></w:numPr></w:pPr><w:r><w:t>Second</w:t></w:r></w:p>
<w:p><w:pPr><w:pStyle w:val="IntenseQuote"/></w:pPr><w:r><w:t>Quote</w:t></w:r></w:p>
<w:p><w:pPr><w:pStyle w:val="Code"/></w:pPr><w:r><w:t>Code</w:t></w:r></w:p>
<w:p><w:pPr><w:pageBreakBefore/></w:pPr><w:r><w:t>Top</w:t><w:br w:type="page"/><w:t>Next</w:t></w:r></w:p>
<w:p><w:r><w:drawing><wp:inline><wp:docPr descr="A lake"/><a:graphic><a:blip r:embed="pic"/></a:graphic></wp:inline></w:drawing></w:r></w:p>
<w:p><w:r><w:pict><v:imagedata r:id="pic"/></w:pict></w:r></w:p>
<w:p><w:r><w:t>Before</w:t></w:r></w:p>
<w:tbl>
 <w:tr><w:trPr><w:tblHeader/></w:trPr>
  <w:tc><w:tcPr><w:gridSpan w:val="2"/><w:vMerge w:val="restart"/></w:tcPr><w:p><w:r><w:t>Wide</w:t></w:r></w:p></w:tc>
  <w:tc><w:p><w:r><w:t>Left</w:t></w:r></w:p></w:tc>
 </w:tr>
 <w:tr>
  <w:tc><w:tcPr><w:gridSpan w:val="2"/><w:vMerge/></w:tcPr><w:p/></w:tc>
  <w:tc><w:p><w:r><w:t>Right</w:t></w:r></w:p></w:tc>
 </w:tr>
</w:tbl>
<w:p><w:r><w:t>After</w:t></w:r></w:p>
</w:body></w:document>)";

struct Fixture {
    fs::path dir = fs::temp_directory_path() /
        ("docucraft-word-" + std::to_string(std::chrono::steady_clock::now().time_since_epoch().count()));
    fs::path path = dir / "field.docx", font = dir / "body.cff";
    Fixture() {
        assert(fs::create_directory(dir));
        fz_context* ctx = fz_new_context(nullptr, nullptr, 0);
        assert(ctx);
        int length = 0;
        auto bytes = fz_lookup_base14_font(ctx, "Helvetica", &length);
        assert(bytes && length > 0);
        std::ofstream(font, std::ios::binary).write(reinterpret_cast<const char*>(bytes), length);
        fz_drop_context(ctx);
        ZipWriter zip;
        assert(zip.open(path));
        auto add = [&](const char* name, const std::string& xml) {
            assert(zip.addEntry(name, reinterpret_cast<const uint8_t*>(xml.data()), xml.size()));
        };
        add("word/document.xml", story);
        add("docProps/core.xml", "<cp:coreProperties><dc:title>Walking</dc:title><dc:creator>Sky</dc:creator></cp:coreProperties>");
        add("word/styles.xml", R"(<s:styles>
          <s:docDefaults><s:rPrDefault><s:rPr><s:sz s:val="24"/></s:rPr></s:rPrDefault></s:docDefaults>
          <s:style s:styleId="Section"><s:name s:val="标题 2"/></s:style>
          <s:style s:styleId="Parent"><s:pPr><s:outlineLvl s:val="2"/></s:pPr></s:style>
          <s:style s:styleId="Child"><s:basedOn s:val="Parent"/></s:style></s:styles>)");
        add("word/numbering.xml", R"(<w:numbering><w:abstractNum w:abstractNumId="a">
          <w:lvl w:ilvl="0"><w:start w:val="3"/><w:numFmt w:val="decimal"/></w:lvl>
          <w:lvl w:ilvl="1"><w:numFmt w:val="bullet"/></w:lvl></w:abstractNum>
          <w:num w:numId="5"><w:abstractNumId w:val="a"/></w:num></w:numbering>)");
        add("word/footnotes.xml", R"(<w:footnotes><w:footnote w:id="7">
          <w:p><w:r><w:footnoteRef/><w:t>Only once</w:t></w:r></w:p></w:footnote></w:footnotes>)");
        add("word/_rels/document.xml.rels", R"(<Relationships>
          <Relationship Id="url" Target="https://example.org/route" TargetMode="External"/>
          <Relationship Id="pic" Target="media/map%20one.jpg"/></Relationships>)");
        Bitmap8 image{32, 16, std::vector<uint8_t>(512, 128)};
        std::vector<uint8_t> jpeg;
        assert(encodeJpegGray(image, 90, &jpeg));
        assert(zip.addEntry("word/media/map one.jpg", jpeg.data(), jpeg.size()));
        assert(zip.close());
    }
    ~Fixture() { fs::remove_all(dir); }
};

void documentStructure(const Document& doc) {
    assert(doc.title == "Walking" && doc.author == "Sky");
    const auto& b = doc.blocks;
    assert(b.size() == 20);
    for (int i = 0; i < 3; ++i)
        assert(b[i].kind == BlockKind::Heading && b[i].level == i + 1);
    const Block& rich = b[3];
    assert(rich.cssTextAlign == 1 && rich.cssTextIndentEm == 2);
    assert(rich.cssMarginTopEm == 1 && rich.cssMarginBottomEm == .5f);
    const auto& r = rich.runs;
    assert(r.size() == 9 && r[0].kind == InlineKind::Strong && r[1].kind == InlineKind::Emphasis);
    assert(r[2].kind == InlineKind::Code && r[3].kind == InlineKind::Superscript);
    assert(r[4].kind == InlineKind::Subscript && r[5].text == "\t" && r[6].kind == InlineKind::LineBreak);
    assert(r[7].linkTarget == "https://example.org/route" && r[7].text == "Map");
    assert(r[8].kind == InlineKind::Superscript && !r[8].text.empty());
    assert(b[4].cssFontSizeEm > 0 && b[4].cssFontSizeEm < 1 && b[4].cssTextIndentEm > 0);
    assert(b[4].runs.back().text == "Only once");
    assert(b[5].runs.back().text == r[8].text && b[5].runs.back().kind == InlineKind::Superscript);
    assert(b[6].kind == BlockKind::OrderedItem && b[6].level == 3 && b[6].runs.front().text == "3. ");
    assert(b[7].kind == BlockKind::UnorderedItem && b[7].listDepth == 1);
    assert(b[8].kind == BlockKind::OrderedItem && b[8].level == 4);
    assert(b[9].kind == BlockKind::Blockquote && b[10].kind == BlockKind::CodeBlock);
    assert(b[11].kind == BlockKind::PageBreak && b[12].runs.front().text == "Top");
    assert(b[13].kind == BlockKind::PageBreak && b[14].runs.front().text == "Next");
    assert(b[15].kind == BlockKind::Image && b[16].kind == BlockKind::Image);
    assert(doc.images.size() == 1 && b[15].imageIndex == 0 && b[16].imageIndex == 0);
    assert(doc.images[0].width == 32 && doc.images[0].height == 16 && doc.images[0].altText == "A lake");
    const auto& rows = b[18].rows;
    assert(b[18].kind == BlockKind::Table && rows.size() == 2);
    assert(rows[0].cells.size() == 2 && rows[1].cells.size() == 1);
    const auto& wide = rows[0].cells[0];
    assert(wide.colspan == 2 && wide.rowspan == 2 && wide.isHeader);
    assert(!rows[1].cells[0].isHeader && rows[1].cells[0].runs[0].text == "Right");
}

void finalPage(const Document& doc, const fs::path& font) {
    FontFace face;
    assert(face.open(font.u8string()));
    FontSet fonts;
    fonts.regular = &face;
    NullLogger log;
    for (bool vertical : {false, true}) {
        Options opts;
        if (vertical) opts.orientation = Orientation::VerticalRtl;
        auto layout = [&](const Document& input) {
            return vertical ? VerticalLayout(opts, fonts, &log).run(input)
                            : HorizontalLayout(opts, fonts, &log).run(input);
        };
        Document sample;
        sample.blocks = {doc.blocks[12], doc.blocks[13], doc.blocks[14], doc.blocks[13]};
        auto text = layout(sample);
        assert(text.pages.size() == 2 && !text.pages.back().glyphs.empty());
        assert(text.blockPageIndex[2] == 1 && text.blockPageIndex.back() == 1);
        sample.images = doc.images;
        sample.blocks = {doc.blocks[15]};
        sample.blocks.front().imageFullPage = true;
        auto image = layout(sample);
        assert(image.pages.size() == 1 && image.pages.front().images.size() == 1);
        assert(image.blockPageIndex.front() == 0);
    }
}

void verticalTable(const Document& doc, const fs::path& font) {
    Document excerpt;
    excerpt.blocks.assign(doc.blocks.end() - 3, doc.blocks.end());
    Options opts;
    opts.pageWidth = 940;
    opts.pageHeight = 760;
    opts.orientation = Orientation::VerticalRtl;
    FontFace face;
    assert(face.open(font.u8string()));
    FontSet fonts;
    fonts.regular = &face;
    NullLogger log;
    auto laid = VerticalLayout(opts, fonts, &log).run(excerpt);
    assert(laid.pages.size() == 1);
    const auto& page = laid.pages.front();
    assert(page.rects.size() == 3 && !page.glyphs.empty());
    const auto& merged = page.rects[0];
    assert(merged.borderWidth > 0 && merged.w > page.rects[1].w);
    assert(std::abs(merged.h - page.rects[1].h - page.rects[2].h) < .1f);
    assert(page.glyphs.front().rotated && page.glyphs.back().rotated);
    assert(page.glyphs.front().x > page.rects[1].x + page.rects[1].w);
    assert(page.glyphs.back().x < merged.x);
    bool found = false;
    for (const auto& g : page.glyphs) {
        if (g.sourceUtf8 == "W") {
            assert(!g.rotated && g.x > merged.x && g.x < merged.x + merged.w);
            found = true;
        }
    }
    assert(found);
    for (int i = 0; i < 60; ++i) {
        TableRow row;
        TableCell cell;
        cell.colspan = 3;
        cell.runs.push_back({InlineKind::Text, "Row"});
        row.cells.push_back(cell);
        excerpt.blocks[1].rows.push_back(row);
    }
    auto multi = VerticalLayout(opts, fonts, &log).run(excerpt);
    assert(multi.pages.size() > 2 && multi.pages.back().glyphs.back().rotated);
    int rows = 0;
    for (const auto& p : multi.pages) {
        for (const auto& span : p.textSpans)
            if (span.utf8 == "Row") ++rows;
    }
    assert(rows == 60);

    // A column at the natural width of its longest word fits the entire
    // word even when subtracting cell padding in fractional pixels.
    opts.fontSize = 19;
    auto& cell = excerpt.blocks[1].rows[1].cells.front();
    cell.runs.front().text = "step0000000";
    for (int margin : {40, 60, 99, 134}) {
        opts.marginLeft = margin;
        const auto fitted = HorizontalLayout(opts, fonts, &log).runTable(excerpt.blocks[1]);
        bool intact = false;
        for (const auto& span : fitted.front().textSpans)
            intact |= span.utf8 == "step0000000";
        assert(intact);
    }
}

void partRelationships(const Fixture& f) {
    const auto path = f.dir / "relationships.docx";
    ZipWriter zip;
    assert(zip.open(path));
    auto add = [&](const char* name, const std::string& xml) {
        assert(zip.addEntry(name, reinterpret_cast<const uint8_t*>(xml.data()), xml.size()));
    };
    add("word/document.xml", R"(<document><body><p>
        <hyperlink r:id="url"><r><t>Main</t></r></hyperlink>
        <r><drawing><blip r:embed="picture"/></drawing><footnoteReference id="1"/></r>
        </p></body></document>)");
    add("word/footnotes.xml", R"(<footnotes><footnote id="1"><p>
        <hyperlink r:id="url"><r><t>Footnote</t></r></hyperlink>
        <r><drawing><blip r:embed="picture"/></drawing></r>
        </p></footnote></footnotes>)");
    for (bool note : {false, true}) {
        const std::string key = note ? "note" : "main";
        add(note ? "word/_rels/footnotes.xml.rels" : "word/_rels/document.xml.rels",
            "<Relationships><Relationship Id='url' Target='https://example.org/" + key +
            "' TargetMode='External'/><Relationship Id='picture' Target='media/" + key +
            ".jpg'/></Relationships>");
        const int width = note ? 12 : 24;
        Bitmap8 image{width, 10, std::vector<uint8_t>(width * 10, 128)};
        std::vector<uint8_t> jpeg;
        assert(encodeJpegGray(image, 90, &jpeg));
        assert(zip.addEntry("word/media/" + key + ".jpg", jpeg.data(), jpeg.size()));
    }
    assert(zip.close());
    Document doc;
    assert(parseDocx(path, &doc) == INK_OK);
    std::vector<std::string> links;
    std::vector<int> widths;
    for (const auto& block : doc.blocks) {
        if (block.kind == BlockKind::Image) widths.push_back(doc.images.at(block.imageIndex).width);
        for (const auto& run : block.runs)
            if (!run.linkTarget.empty()) links.push_back(run.linkTarget);
    }
    assert((links == std::vector<std::string>{"https://example.org/main", "https://example.org/note"}));
    assert((widths == std::vector<int>{24,12}));
}

void overlappingHeader(Options opts, const FontSet& fonts, Logger* log) {
    // The left header reaches the second row. A new cell in that row
    // continues through the body, so the first two rows cannot repeat.
    Document doc;
    auto& grid = doc.blocks.emplace_back();
    grid.kind = BlockKind::Table;
    grid.rows.resize(39);
    for (const auto* label : {"First", "Last"}) {
        auto& head = grid.rows[0].cells.emplace_back();
        head.isHeader = true;
        head.rowspan = grid.rows[0].cells.size() == 1 ? 2 : 1;
        head.runs.push_back({InlineKind::Text, label});
    }
    auto& right = grid.rows[1].cells.emplace_back();
    right.rowspan = 38;
    for (int i = 0; i < 64; ++i) {
        if (i) right.runs.push_back({InlineKind::LineBreak, {}});
        right.runs.push_back({InlineKind::Text, "R" + std::to_string(i)});
    }
    for (int i = 2; i < 39; ++i)
        grid.rows[i].cells.emplace_back().runs.push_back({InlineKind::Text, "L" + std::to_string(i)});

    for (bool vertical : {false, true}) {
        opts.orientation = vertical ? Orientation::VerticalRtl : Orientation::HorizontalLtr;
        auto pages = vertical ? VerticalLayout(opts, fonts, log).run(doc).pages
                              : HorizontalLayout(opts, fonts, log).runTable(grid);
        assert(pages.size() > 1);
        int first = 0, last = 0, l = 2, r = 0;
        for (const auto& page : pages) {
            assert(!page.textSpans.empty());
            for (const auto& span : page.textSpans) {
                assert(span.y >= opts.marginTop);
                assert(span.y + span.h <= opts.pageHeight - opts.marginBottom + .01f);
                if (span.utf8 == "First") ++first;
                else if (span.utf8 == "Last") ++last;
                else if (span.utf8.front() == 'L') assert(span.utf8 == "L" + std::to_string(l++));
                else assert(span.utf8 == "R" + std::to_string(r++));
            }
        }
        assert(first == 1 && last == 1 && l == 39 && r == 64);
    }
}

void wideTableHeader(Options opts, const FontSet& fonts, Logger* log) {
    // Two columns fit per group. Only the first group has a merged header.
    opts.pageWidth = 420;
    opts.marginLeft = opts.marginRight = 50;
    // Page three has space for only one of the two incoming header rows.
    opts.pageHeight = 850;
    opts.marginTop = opts.marginBottom = 50;
    opts.footerProgress = false;
    opts.lineHeightMul = 1.7;
    opts.fontSize = 24;
    Document doc;
    auto& grid = doc.blocks.emplace_back();
    grid.kind = BlockKind::Table;
    for (int r = 0; r < 34; ++r) {
        auto& row = grid.rows.emplace_back();
        const std::string label = r == 0 ? "H" : r == 1 ? "S" : "Wide" + std::to_string(r);
        for (int c = 0; c < 4; ++c) {
            if (r == 1 && c == 0) continue;
            auto& cell = row.cells.emplace_back();
            cell.isHeader = r < 2;
            if (r == 0 && c == 0) cell.rowspan = 2;
            cell.runs.push_back({InlineKind::Text, label + std::to_string(c)});
        }
    }
    for (bool vertical : {false, true}) {
        opts.orientation = vertical ? Orientation::VerticalRtl : Orientation::HorizontalLtr;
        auto pages = vertical ? VerticalLayout(opts, fonts, log).run(doc).pages
                              : HorizontalLayout(opts, fonts, log).runTable(grid);
        int nextRow = 2, groupPages = 0;
        for (const auto& page : pages) {
            int top = 0, sub = 0;
            for (const auto& span : page.textSpans) {
                if (span.utf8 == "H3") ++top;
                if (span.utf8 == "S3") ++sub;
                if (span.utf8.find("Wide") == 0 && span.utf8.back() == '3') {
                    assert(top == 1 && sub == 1);
                    assert(span.utf8 == "Wide" + std::to_string(nextRow++) + "3");
                }
            }
            assert(top == sub);
            groupPages += top;
        }
        assert(nextRow == 34 && groupPages > 1);
    }
}

void overflowingTables(const fs::path& font) {
    Options opts;
    opts.pageWidth = 900;
    opts.pageHeight = 540;
    opts.fontSize = 20;
    FontFace face;
    assert(face.open(font.u8string()));
    FontSet fonts;
    fonts.regular = &face;
    NullLogger log;
    overlappingHeader(opts, fonts, &log);
    wideTableHeader(opts, fonts, &log);
    const Options base = opts;
    struct Example { int rows, lineCount; bool header; };
    const Example examples[] = {{38, 1, false}, {1, 100, false}, {64, 64, false},
                                {3, 103, true}, {1, 490, false}};
    for (auto [rows, lineCount, header] : examples) {
        const bool merged = rows > 1;
        opts = base;
        opts.fontSize = header ? 19 : 20;
        // Two pages of 245 fractional-height lines each. Per-line float
        // accumulation can place the last line just beyond the measured cell.
        if (lineCount == 490) {
            opts.pageHeight = 5400;
            opts.marginTop = opts.marginBottom = 48;
            opts.fontSize = 12;
            opts.lineHeightMul = 1.8;
            opts.footerProgress = false;
        }
        Block grid;
        grid.kind = BlockKind::Table;
        grid.rows.resize(rows);
        TableCell left;
        left.rowspan = rows;
        left.colspan = merged ? 2 : 1;
        for (int i = 0; i < lineCount; ++i) {
            if (i) left.runs.push_back({InlineKind::LineBreak, {}});
            left.runs.push_back({InlineKind::Text, "L" + std::to_string(i)});
        }
        grid.rows.front().cells.push_back(left);
        if (merged) {
            for (int i = 0; i < rows; ++i) {
                TableCell right;
                right.runs.push_back({InlineKind::Text, "R" + std::to_string(i)});
                grid.rows[i].cells.push_back(right);
            }
        }
        if (header) {
            TableCell title;
            title.colspan = 3;
            title.isHeader = true;
            title.runs.push_back({InlineKind::Text, "Header"});
            grid.rows.insert(grid.rows.begin(), TableRow{{title}});
        }
        Document excerpt;
        excerpt.blocks.push_back(grid);
        for (bool vertical : {false, true}) {
            opts.orientation = vertical ? Orientation::VerticalRtl : Orientation::HorizontalLtr;
            auto pages = vertical ? VerticalLayout(opts,fonts,&log).run(excerpt).pages
                                  : HorizontalLayout(opts,fonts,&log).runTable(grid);
            assert(pages.size() > 1);
            if (lineCount == 490) assert(pages.size() == 2);
            int l = 0, r = 0;
            for (const auto& page : pages) {
                assert(!page.rects.empty() && !page.textSpans.empty());
                if (header) assert(page.textSpans.front().utf8 == "Header");
                if (lineCount == 490) assert(page.textSpans.size() == 245);
                const auto& first = page.rects.at(header ? 1 : 0);
                float rightHeight = 0;
                assert(first.h > 0 && first.y + first.h <= opts.pageHeight - opts.marginBottom + .01f);
                for (size_t i = header ? 2 : 1; i < page.rects.size(); ++i) {
                    const auto& cell = page.rects[i];
                    assert(std::abs(first.x + first.w - cell.x) < .01f);
                    rightHeight += cell.h;
                }
                if (merged) assert(std::abs(rightHeight - first.h) < .01f);
                else assert(page.rects.size() == 1);
                for (const auto& span : page.textSpans) {
                    if (header && span.utf8 == "Header") continue;
                    assert(span.y >= first.y && span.y + span.h <= first.y + first.h + .01f);
                    if (span.x < first.x + first.w) assert(span.utf8 == "L" + std::to_string(l++));
                    else assert(span.utf8 == "R" + std::to_string(r++));
                }
            }
            assert(l == lineCount && r == (merged ? rows : 0));
        }
    }
}

void spacesAndMissingArt(const Fixture& f) {
    const auto input = f.dir / "plain.docx";
    ZipWriter zip;
    assert(zip.open(input));
    const std::string xml = R"(<document><body><sdt><sdtContent><p>
        <r><t>North</t></r><r><t xml:space="preserve"> </t></r>
        <r><drawing><blip r:embed="missing"/></drawing></r>
        <r><t>field</t></r></p></sdtContent></sdt></body></document>)";
    assert(zip.addEntry("word/document.xml", reinterpret_cast<const uint8_t*>(xml.data()), xml.size()));
    assert(zip.close());
    Document doc;
    assert(parseDocx(input, &doc) == INK_OK && doc.blocks.size() == 1);
    std::string text;
    for (const auto& run : doc.blocks.front().runs) text += run.text;
    assert(text == "North field" && doc.images.empty());
}

void officeMath(const Fixture& f) {
    const auto input = f.dir / "equations.docx";
    const std::string xml = R"(<w:document><w:body>
      <w:p><w:r><w:t>Energy </w:t></w:r><m:oMath><m:r><m:t>E=m</m:t></m:r><m:sSup>
      <m:e><m:r><m:t>c</m:t></m:r></m:e><m:sup><m:r><m:t>2</m:t></m:r></m:sup></m:sSup></m:oMath></w:p>
      <w:p><m:oMathPara><m:oMath><m:f><m:num><m:r><m:t>p</m:t></m:r></m:num>
      <m:den><m:r><m:t>q</m:t></m:r></m:den></m:f></m:oMath></m:oMathPara></w:p></w:body></w:document>)";
    ZipWriter zip;
    assert(zip.open(input));
    assert(zip.addEntry("word/document.xml", reinterpret_cast<const uint8_t*>(xml.data()), xml.size()));
    assert(zip.close());
    Document doc;
    assert(parseDocx(input, &doc) == INK_OK && doc.blocks.size() == 2);
    assert(doc.blocks[0].runs.back().kind == InlineKind::Superscript);
    assert(doc.blocks[1].kind == BlockKind::MathBlock);
    assert(doc.blocks[1].runs.front().mathSource == R"(\frac{p}{q})");
}

void corruptOrCancelled(const Fixture& f) {
    Document doc;
    doc.title = "Unchanged";
    assert(parseDocx(f.dir / "missing.docx", &doc, nullptr) == INK_ERR_OPEN_INPUT);
    const auto bad = f.dir / "bad.docx";
    std::ofstream(bad) << "bad zip";
    assert(parseDocx(bad, &doc, nullptr) == INK_ERR_PARSE);
    // A well-formed XML payload with a bad ZIP CRC must not be published.
    std::ifstream in(f.path, std::ios::binary);
    std::string bytes{std::istreambuf_iterator<char>(in), {}};
    auto pos = bytes.find("North");
    assert(pos != std::string::npos);
    bytes[pos] = 'S';
    std::ofstream(bad, std::ios::binary).write(bytes.data(), bytes.size());
    assert(parseDocx(bad, &doc, nullptr) == INK_ERR_PARSE);
    bytes[pos] = 'N';
    const auto centralDir = bytes.find("PK\x01\x02");
    assert(centralDir != std::string::npos);
    std::ofstream(bad, std::ios::binary).write(bytes.data(), centralDir);
    assert(parseDocx(bad, &doc) == INK_ERR_PARSE);
    CancelScope scope("stop-docx");
    ink_cancel("stop-docx");
    assert(parseDocx(f.path, &doc, nullptr) == INK_ERR_CANCELLED);
    assert(doc.blocks.empty() && doc.title == "Unchanged");
}

void noRoomForTable(const Fixture& f) {
    const auto input = f.dir / "tight.docx";
    const auto output = f.dir / "tight.pdf";
    ZipWriter zip;
    assert(zip.open(input));
    const std::string xml = R"(<document><body><tbl><tr><tc><p><r><t>One line</t></r></p>
        </tc></tr></tbl></body></document>)";
    assert(zip.addEntry("word/document.xml", reinterpret_cast<const uint8_t*>(xml.data()), xml.size()));
    assert(zip.close());
    for (auto orientation : {"horizontal", "vertical-rtl"}) {
        nlohmann::json opts = {{"fontPath", f.font.u8string()}, {"pageWidth", 900},
            {"pageHeight", 540}, {"fontSize", 20}, {"marginTop", 269}, {"marginBottom", 270},
            {"orientation", orientation}};
        assert(ink_convert(input.u8string().c_str(), output.u8string().c_str(), opts.dump().c_str(),
                           "tight", nullptr, nullptr, nullptr, nullptr) == INK_ERR_LAYOUT);
        assert(!fs::exists(output));
    }
}

void pipeline(const Fixture& f) {
    const auto src = f.path.u8string();
    for (auto orientation : {"horizontal", "vertical-rtl"}) {
        const auto out = (f.dir / (std::string(orientation) + ".pdf")).u8string();
        nlohmann::json opts = {{"fontPath", f.font.u8string()}, {"pageWidth", 880},
              {"pageHeight", 960}, {"fontSize", 20}, {"orientation", orientation}};
        assert(ink_convert(src.c_str(), out.c_str(), opts.dump().c_str(), "docx",
                           nullptr, nullptr, nullptr, nullptr) == INK_OK);
        assert(fs::file_size(fs::u8path(out)) > 256);
    }
    assert(ink_extract(src.c_str(), "{}", f.dir.u8string().c_str(), "extract",
                       nullptr, nullptr, nullptr, nullptr) == INK_OK);
    auto j = nlohmann::json::parse(std::ifstream(f.dir / "source.json"));
    assert(j.at("format") == "docx" && j.at("title") == "Walking");
    assert(j.at("blocks")[18].at("spans")[0][0] == nlohmann::json::array({2, 2, 1}));
    assert(fs::exists(f.dir / j["blocks"][15]["image"].get<std::string>()));
    auto all = j.at("blocks").dump();
    assert(all.find("Only once") != std::string::npos && all.find("Only once") == all.rfind("Only once"));
}
}  // namespace

int main() {
    Fixture sample;
    Document doc;
    assert(parseDocx(sample.path, &doc, nullptr) == INK_OK);
    documentStructure(doc);
    finalPage(doc, sample.font);
    verticalTable(doc, sample.font);
    partRelationships(sample);
    overflowingTables(sample.font);
    spacesAndMissingArt(sample);
    officeMath(sample);
    corruptOrCancelled(sample);
    noRoomForTable(sample);
    pipeline(sample);
}
