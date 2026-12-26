// Exercise the PDF interpreter, structure tree and actual rendered crops.
#include "parser/pdf_parser.h"

#include <algorithm>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <string>
#include <vector>

using namespace docucraft;

namespace {
int failures = 0;
void check(bool ok, const char* what) {
    if (!ok) {
        std::fprintf(stderr, "FAIL: %s\n", what);
        ++failures;
    }
}

std::string stream(const std::string& data, const std::string& extra = {}) {
    return "<< " + extra + " /Length " + std::to_string(data.size()) + " >>\nstream\n" +
           data + "\nendstream";
}

Document parse(const std::string& content, const std::string& catalog = {},
               const std::vector<std::string>& extra = {}, int width = 600) {
    std::vector<std::string> objects{
        "<< /Type /Catalog /Pages 2 0 R " + catalog + " >>",
        "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 " + std::to_string(width) + " 800] /Contents 4 0 R "
        "/StructParents 0 /Resources << /Font << /F 5 0 R >> /XObject << /Icon 6 0 R >> >> >>",
        stream(content),
        "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
        stream("0F000FF0000F0F00>", "/Type /XObject /Subtype /Image /Width 8 /Height 8 "
               "/BitsPerComponent 1 /ColorSpace /DeviceGray /Filter /ASCIIHexDecode")};
    objects.insert(objects.end(), extra.begin(), extra.end());
    const auto path = std::filesystem::path("pdf_formula_and_reflow_fixture.pdf");
    std::ofstream out(path, std::ios::binary);
    out << "%PDF-1.7\n";
    std::string offsets = "0000000000 65535 f \n";
    for (size_t k = 0; k < objects.size(); ++k) {
        char line[40];
        std::snprintf(line, sizeof(line), "%010lld 00000 n \n", (long long)out.tellp());
        offsets += line;
        out << k + 1 << " 0 obj\n" << objects[k] << "\nendobj\n";
    }
    const auto xref = out.tellp();
    out << "xref\n0 " << objects.size() + 1 << "\n" << offsets
        << "trailer\n<< /Size " << objects.size() + 1 << " /Root 1 0 R >>\nstartxref\n"
        << xref << "\n%%EOF\n";
    out.close();
    Document doc;
    check(out.good() && parsePdf(path, &doc, nullptr), "read synthetic PDF");
    std::filesystem::remove(path);
    return doc;
}

void wideDisplay() {
    const auto doc = parse(R"(
        BT /F 12 Tf 40 715 Td (A wide landscape page with a long equation.) Tj ET
        BT /F 36 Tf 254 600 Td (x = a + b + c + d + e + f + g + h + i + j + k) Tj ET
    )", {}, {}, 1200);
    check(doc.images.size() == 1 && doc.images[0].formula &&
          doc.images[0].rawBytes.size() > 25 &&
          doc.images[0].rawBytes[18] * 256 + doc.images[0].rawBytes[19] > 2600,
          "a wide formula still renders at four pixels per source point");
}

std::string text(const Block& b) {
    std::string s;
    for (const auto& r : b.runs) s += r.text;
    return s;
}

void displays() {
    const auto doc = parse(R"(
        BT /F 12 Tf 50 720 Td (Before the expression) Tj ET
        BT /F 12 Tf 272 680 Td (x =) Tj ET
        BT /F 9 Tf 301 674 Td (c - d) Tj ET
        BT /F 9 Tf 301 688 Td (a + b) Tj ET
        0.6 w 297 684 m 326 684 l S
        BT /F 12 Tf 50 640 Td (After the expression) Tj ET
        BT /F 12 Tf 267 590 Td (E = mc^2) Tj ET
        BT /F 12 Tf 231 545 Td (Ordinary prose with x = 1) Tj ET
        BT /F 12 Tf 50 505 Td (y = x + 2) Tj ET
        130 400 340 60 re 235 400 m 235 460 l 130 430 m 470 430 l S
        BT /F 12 Tf 150 440 Td (Left) Tj ET
        BT /F 12 Tf 275 440 Td (x = y + 2) Tj ET
        BT /F 12 Tf 150 410 Td (Right) Tj ET
        BT /F 12 Tf 275 410 Td (x = y + 3) Tj ET
    )");
    std::vector<size_t> images;
    std::string prose;
    int tables = 0;
    for (size_t i = 0; i < doc.blocks.size(); ++i) {
        const auto& b = doc.blocks[i];
        if (b.kind == BlockKind::Image) images.push_back(i);
        if (b.kind == BlockKind::Table && b.rows.size() == 2 &&
            b.rows[0].cells.size() == 2 && !b.rows[0].cells[1].runs.empty() &&
            b.rows[0].cells[1].runs.front().text == "x = y + 2")
            ++tables;
        prose += text(b);
    }
    check(tables == 1, "formula-like cells stay in their table");
    check(prose.find("Ordinary prose with x = 1") != std::string::npos &&
          prose.find("y = x + 2") != std::string::npos, "prose and off-center math stay text");
    check(prose.find("a + b") == std::string::npos && prose.find("c - d") == std::string::npos &&
          prose.find("x =") == prose.find("x = 1"), "no duplicated formula fragments");
    check(images.size() == 2, "one image per display, including the stacked fraction");
    if (images.size() != 2) return;
    check(images[0] == 1 && images[1] == 3 && text(doc.blocks[0]) == "Before the expression" &&
          text(doc.blocks[2]) == "After the expression", "formula is a paragraph boundary");
    const auto& stacked = doc.images.at(doc.blocks[images[0]].imageIndex);
    const auto& simple = doc.images.at(doc.blocks[images[1]].imageIndex);
    check(stacked.formula && stacked.formulaText.empty(), "no guessed original for stacked math");
    check(simple.formula && simple.formulaText == "E = mc^2", "exact reliable formula text");
    const auto& png = stacked.rawBytes;
    check(png.size() > 25 && png[0] == 137 && png[1] == 'P' && png[2] == 'N' && png[3] == 'G' &&
          png[25] == 0 && png[16] == 0 && png[17] == 0 &&
          (png[18] * 256 + png[19]) >= 4 * (326 - 272) &&
          (png[18] * 256 + png[19]) <= 4 * (326 - 272 + 10),
          "grayscale PNG crop at four pixels per point covers the fraction bar");
}

void proseAndScripts() {
    const auto doc = parse(R"(
        BT /F 12 Tf 261 715 Td (Go to x = 1) Tj ET
        BT /F 12 Tf 267 680 Td (2025/12/15) Tj ET
        BT /F 12 Tf 290 645 Td (C++) Tj ET
        BT /F 12 Tf 245 610 Td (See) Tj ET
        BT /F 12 Tf 286 610 Td (x = 2) Tj ET
        BT /F 12 Tf 340 610 Td (here) Tj ET
        BT /F 12 Tf 273 560 Td (f = x) Tj ET
        BT /F 8 Tf 301 566 Td (2) Tj ET
        BT /F 12 Tf 310 560 Td (+ y) Tj ET
    )");
    std::string prose;
    for (const auto& b : doc.blocks) prose += text(b);
    check(prose.find("Go to x = 1") != std::string::npos &&
          prose.find("2025/12/15") != std::string::npos && prose.find("C++") != std::string::npos &&
          prose.find("x = 2") != std::string::npos, "centered prose, date, title and inline math stay text");
    check(doc.images.size() == 1 && doc.images[0].formula && doc.images[0].formulaText.empty() &&
          prose.find("f = x") == std::string::npos && prose.find("+ y") == std::string::npos,
          "one display with raised fragment, no flattened source");
}

void inlineFractions() {
    for (const std::string bar : {"0.5 w 122 683 m 132 683 l S", ""}) {
        const auto doc = parse(R"(
            BT /F 12 Tf 50 680 Td (The ratio is) Tj ET
            BT /F 8 Tf 125 675 Td (7) Tj ET
            BT /F 12 Tf 138 680 Td (today.) Tj ET
            BT /F 8 Tf 125 686 Td (3) Tj ET
        )" + bar);
        check(doc.blocks.size() == 1 && text(doc.blocks.front()) == "The ratio is 3 / 7 today.",
              bar.empty() ? "compact stacked fraction in prose" : "ruled fraction in prose");
    }
}

void taggedFraction() {
    const auto doc = parse(R"(
        /P <</MCID 0>> BDC
            BT /F 12 Tf 50 680 Td (The ratio is) Tj ET
            BT /F 8 Tf 125 675 Td (7) Tj ET
            BT /F 12 Tf 138 680 Td (today.) Tj ET
            BT /F 8 Tf 125 686 Td (3) Tj ET
            0.5 w 122 683 m 132 683 l S
        EMC
    )", "/MarkInfo << /Marked true >> /StructTreeRoot 7 0 R", {
        "<< /Type /StructTreeRoot /K [8 0 R] /ParentTree << /Nums [0 [8 0 R]] >> >>",
        "<< /Type /StructElem /S /P /P 7 0 R /Pg 3 0 R /K 0 >>"});
    check(doc.blocks.size() == 1 && text(doc.blocks.front()) == "The ratio is 3 / 7 today.",
          "tagged fraction respects paragraph order");
}

void taggedPage() {
    const auto doc = parse(R"(
        /Lbl <</MCID 0>> BDC BT /F 12 Tf 50 720 Td (1.) Tj ET EMC
        /P <</MCID 1>> BDC BT /F 12 Tf 70 720 Td (First item paragraph) Tj ET EMC
        /P <</MCID 2>> BDC BT /F 12 Tf 70 700 Td (Another paragraph) Tj ET EMC
        /Caption <</MCID 3>> BDC BT /F 12 Tf 70 650 Td (The caption) Tj ET EMC
        /P <</MCID 4>> BDC
            BT /F 12 Tf 70 610 Td (Press) Tj ET
            q 12 0 0 12 105 608 cm /Icon Do Q
            BT /F 12 Tf 120 610 Td (now) Tj ET
        EMC
        /Formula <</MCID 5>> BDC q 90 0 0 35 255 510 cm /Icon Do Q EMC
        /Artifact BMC q 10 0 0 10 80 300 cm /Icon Do Q EMC
    )", "/MarkInfo << /Marked true >> /StructTreeRoot 7 0 R", {
        "<< /Type /StructTreeRoot /K [8 0 R] /ParentTree << /Nums [0 [11 0 R 13 0 R "
        "14 0 R 15 0 R 16 0 R 17 0 R]] >> >>",
        "<< /Type /StructElem /S /Document /P 7 0 R /K [9 0 R 15 0 R 16 0 R 17 0 R] >>",
        "<< /Type /StructElem /S /L /P 8 0 R /K [10 0 R] >>",
        "<< /Type /StructElem /S /LI /P 9 0 R /K [11 0 R 12 0 R] >>",
        "<< /Type /StructElem /S /Lbl /P 10 0 R /Pg 3 0 R /K 0 >>",
        "<< /Type /StructElem /S /LBody /P 10 0 R /K [13 0 R 14 0 R] >>",
        "<< /Type /StructElem /S /P /P 12 0 R /Pg 3 0 R /K 1 >>",
        "<< /Type /StructElem /S /P /P 12 0 R /Pg 3 0 R /K 2 >>",
        "<< /Type /StructElem /S /Caption /P 8 0 R /Pg 3 0 R /K 3 >>",
        "<< /Type /StructElem /S /P /P 8 0 R /Pg 3 0 R /K 4 >>",
        "<< /Type /StructElem /S /Formula /P 8 0 R /Pg 3 0 R /K 5 >>"});
    bool caption = false, first = false, second = false, icon = false, formula = false;
    for (size_t i = 0; i < doc.blocks.size(); ++i) {
        const auto& b = doc.blocks[i];
        if (text(b) == "The caption") caption = b.cssTextAlign == 1;
        if (text(b) == "1. First item paragraph") first = b.kind == BlockKind::OrderedItem;
        if (text(b) == "Another paragraph")
            second = b.kind == BlockKind::Paragraph && b.cssTextIndentEm > 0;
        if (b.kind != BlockKind::Image) continue;
        const auto& image = doc.images.at(b.imageIndex);
        if (b.imageInline) icon = !image.formula && b.inlineWithPrevious && b.inlineWithNext &&
            i > 0 && i + 1 < doc.blocks.size() &&
            text(doc.blocks[i - 1]) == "Press" && text(doc.blocks[i + 1]) == "now";
        if (image.formula) formula = !b.imageInline && image.formulaText.empty();
    }
    check(caption, "center tagged caption");
    check(first && second, "separate and indent subsequent LBody paragraphs");
    check(icon && doc.images.size() == 2, "preserve tagged inline icon in text order, skip artifact");
    check(formula, "tagged image-only formula has no invented text");
}

void outline() {
    const auto doc = parse(R"(
        BT /F 12 Tf 50 700 Td (Body text before this exact bookmark) Tj ET
        BT /F 12 Tf 50 685 Td (Point 004) Tj ET
        BT /F 12 Tf 50 670 Td (Following body text) Tj ET
    )", "/Outlines 7 0 R", {
        "<< /Type /Outlines /First 8 0 R /Last 8 0 R /Count 1 >>",
        "<< /Title (Point 004) /Parent 7 0 R /Dest [3 0 R /Fit] >>"});
    check(doc.importedOutline.size() == 1 && doc.blocks.size() == 3 &&
          doc.blocks[1].kind == BlockKind::Heading && doc.blocks[1].sourceSpineIndex == 0 &&
          text(doc.blocks[1]) == "Point 004", "body-sized outline entry stays separate");
}
}  // namespace

int main() {
    displays();
    wideDisplay();
    proseAndScripts();
    inlineFractions();
    taggedFraction();
    taggedPage();
    outline();
    return failures ? 1 : 0;
}
