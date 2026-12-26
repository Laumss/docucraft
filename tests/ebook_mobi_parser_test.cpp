#include "parser/ebook_mobi_parser.h"
#include "parser/mobi_parser.h"
#include "mobi_fixture.h"
#include "encode/jpeg.h"
#include "util/cancel.h"

#include <algorithm>
#include <cassert>
#include <chrono>
#include <mupdf/fitz.h>
#include <nlohmann/json.hpp>

namespace fs = std::filesystem;
using namespace docucraft;
using namespace fixture;

namespace {
Bytes vint(uint32_t n) {
    Bytes value(1, char(0x80 | (n & 127)));
    while ((n >>= 7)) value.insert(value.begin(), char(n & 127));
    return value;
}

Bytes entry(const Bytes& label, unsigned mask, std::initializer_list<unsigned> values) {
    Bytes data = number(label.size(), 1) + label + number(mask, 1);
    for (auto n : values) data += vint(n);
    return data;
}

void index(std::vector<Bytes>& records, const Bytes& tags,
           const std::vector<Bytes>& rows, const Bytes& strings = {}) {
    Bytes meta = "INDX" + number(192) + Bytes(184,0);
    put(meta, 24, 1);
    put(meta, 36, rows.size());
    put(meta, 52, !strings.empty());
    records.push_back(meta + "TAGX" + number(tags.size() + 16) + number(1) + tags + number(1));
    Bytes table = "IDXT";
    Bytes data = "INDX" + number(192) + Bytes(184,0);
    for (const auto& row : rows) {
        table += number(data.size(), 2);
        data += row;
    }
    put(data, 20, data.size());
    put(data, 24, rows.size());
    records.push_back(data + table);
    if (!strings.empty()) records.push_back(strings);
}

std::vector<Bytes> kf8(const Bytes& jpeg, const Bytes& font) {
    Bytes skeleton = "<html><body></body></html>";
    Bytes west = "<p class='cite'>Western coast</p><img src='kindle:embed:0001?mime=image/jpeg'/>";
    Bytes east = "<p>Eastern hills</p>";
    unsigned split = skeleton.size() + west.size();
    Bytes html = skeleton + west + skeleton + east;
    Bytes text = html + ".cite { text-align:center; font-family:Trail }"
        "@font-face {font-family:Trail;src:url(kindle:embed:0002)}";
    Bytes h = header(text, 8);
    put(h, 192, 4);
    put(h, 196, 2);
    put(h, 248, 5);
    put(h, 252, 7);
    put(h, 244, 9);
    Bytes scrambled = font;
    for (size_t i = 0; i < std::min<size_t>(1040, font.size()); ++i)
        scrambled[i] ^= "abcd"[i % 4];
    Bytes resource = "FONT" + number(font.size()) + number(2) + number(28)
        + number(4) + number(24) + "abcd" + scrambled;
    Bytes fdst = "FDST" + number(12) + number(2) + number(0) + number(html.size())
        + number(html.size()) + number(text.size());
    std::vector<Bytes> records{h, text, jpeg, resource, fdst};
    index(records, number(0x03010100) + number(0x04010200) + number(0x06020400),
          {entry("0000000012", 7, {0,0,0,unsigned(west.size())}),
           entry(std::to_string(split + 12), 7, {1,1,0,unsigned(east.size())})});
    index(records, number(0x01010300) + number(0x06020c00),
          {entry("SKEL000", 10, {1,1,0,26,0,26}), entry("SKEL001", 10, {1,1,split,26,split,26})});
    index(records, number(0x01010100) + number(0x03010200) + number(0x04010400) + number(0x06020800),
          {entry("00", 15, {12,0,0,0,0}), entry("01", 15, {split + 12,5,1,1,0})},
          vint(4) + "West" + vint(4) + "East");
    return records;
}

Bytes contents(const fs::path& path) {
    std::ifstream in(path, std::ios::binary);
    return {std::istreambuf_iterator<char>(in), {}};
}

void checkKf8(const fs::path& path, const Bytes& font) {
    Document doc;
    assert(parseEbookMobi(path, &doc) == INK_OK);
    assert(doc.blocks.front().runs.front().text == "Western coast");
    assert(doc.blocks.front().cssTextAlign == 1);
    assert(doc.blocks.front().sourceSpineIndex == 0);
    assert(doc.blocks.back().sourceSpineIndex == 1);
    assert(doc.blocks.back().runs.front().text == "Eastern hills");
    assert(doc.images.size() == 1 && doc.images.front().width == 32);
    assert(doc.embeddedFonts.size() == 1);
    auto& face = doc.embeddedFonts[0];
    assert(Bytes(face.bytes.begin(), face.bytes.end()) == font);
    assert(!face.familyKeys.empty() && face.familyKeys.front() == "trail");
    assert(doc.epubToc.size() == 2 && doc.epubToc[0].title == "West");
    assert(doc.epubToc[1].title == "East" && doc.epubToc[1].level == 2);
    assert(doc.epubToc[1].sourceSpineIndex == 1);
}
}

int main() {
    const auto dir = fs::temp_directory_path() /
        ("docucraft-mobi-" + std::to_string(std::chrono::steady_clock::now().time_since_epoch().count()));
    assert(fs::create_directory(dir));
    auto ctx = fz_new_context(nullptr, nullptr, 0);
    assert(ctx);
    int length = 0;
    auto data = fz_lookup_base14_font(ctx, "Helvetica", &length);
    assert(data && length > 0);
    Bytes font(reinterpret_cast<const char*>(data), length);
    fz_drop_context(ctx);
    std::ofstream(dir / "body.cff", std::ios::binary) << font;
    std::vector<uint8_t> image;
    assert(encodeJpegGray(Bitmap8{32, 16, std::vector<uint8_t>(512, 128)}, 90, &image));
    Bytes jpeg(image.begin(), image.end());
    // A fixed-layout combination book has a shared cover, a small auxiliary
    // icon before RESC and an EXTH 202 thumbnail. Keep even a tiny body page.
    {
        std::vector<uint8_t> iconBytes;
        assert(encodeJpegGray(Bitmap8{48, 48, std::vector<uint8_t>(48*48, 90)}, 90, &iconBytes));
        Bytes icon(iconBytes.begin(), iconBytes.end());
        Bytes html = "<body><img src='kindle:embed:0001'/></body>";
        auto extra = exth(122,"true") + exth(201,number(1)) + exth(202,number(4)) + exth(121,number(8));
        auto comicPath = dir / "resources.mobi";
        writeBook(comicPath, {header(html,6,2,extra,4), html, icon, jpeg, icon, "RESC", jpeg,
                              "BOUNDARY", header(html,8), html});
        ComicDocument comic;
        assert(parseMobi(comicPath, &comic, nullptr) == INK_OK);
        assert(comic.pages.size() == 2);
        assert(comic.pages[0].data == iconBytes && comic.pages[1].data == image);
    }
    auto navigation = dir / "navigation.azw3";
    Bytes pagesOnly = "<html><body><img recindex=1><img recindex=2><img recindex=3></body></html>";
    Bytes toc = "<html><body id='calibre_generated_inline_toc'><h2>Table of Contents</h2>"
                "<ul><li><a href='kindle:pos:fid:0000:off:0000000000'>Artwork page 1</a></ul></body></html>";
    writeBook(navigation,{header(pagesOnly + toc,8), pagesOnly + toc, jpeg, jpeg, jpeg});
    assert(isMobiComicBook(navigation));
    Bytes prose = "<html><body><p>A tale.</p><img recindex=1><img recindex=2><img recindex=3></body></html>";
    writeBook(navigation,{header(prose,8), prose, jpeg, jpeg, jpeg});
    assert(!isMobiComicBook(navigation));

    // MOBI6 points at its generated navigation page using a guide reference.
    Bytes guide = "<html><head><guide><reference type=toc filepos=0000000000 /></guide></head>"
                  "<body><img recindex=1><img recindex=2><mbp:pagebreak/>";
    auto tocPos = std::to_string(guide.size());
    guide.replace(guide.find("0000000000") + 10 - tocPos.size(), tocPos.size(), tocPos);
    guide += "<p>Table of Contents</p><p><a filepos=89>Page 1</a></p><mbp:pagebreak/>";
    writeBook(navigation,{header(guide), guide, jpeg, jpeg});
    assert(isMobiComicBook(navigation));
    guide += "<p>After navigation.</p>";
    writeBook(navigation,{header(guide), guide, jpeg, jpeg});
    assert(!isMobiComicBook(navigation));

    auto path = dir / "story.mobi";
    Bytes body = "<body><h1>Title</h1><p><ruby>語<rt>yu</rt></ruby> ordinary text"
                 "<p>Chapter prose<mbp:pagebreak/><p>Second page"
                 "<a filepos=0000000000><sup>1</sup></a><img recindex=00001>"
                 "<p>Footnote text</p><ol><li>Ordered</ol><table><tr><td>Cell<td>Another</table></body>";
    auto pos = std::to_string(body.find("<p>Footnote"));
    body.replace(body.find("0000000000") + 10 - pos.size(), pos.size(), pos);
    writeBook(path, {header(body), body, jpeg});
    Document doc;
    assert(!isMobiComicBook(path));
    assert(parseEbookMobi(path, &doc) == INK_OK);
    assert(doc.title == "Title" && doc.author == "Author");
    assert(doc.blocks.front().kind == BlockKind::Heading);
    assert(doc.blocks.at(1).runs.at(1).kind == InlineKind::Ruby);
    assert(doc.blocks.at(3).kind == BlockKind::PageBreak);
    assert(doc.images.size() == 1 && doc.images[0].width == 32);
    assert(doc.blocks[4].runs.back().linkTarget == "mobi0.xhtml#filepos-" + pos);
    assert(!doc.blocks[6].anchorIds.empty());
    assert(doc.blocks[6].anchorIds.front() == "filepos-" + pos);
    assert(doc.blocks[7].kind == BlockKind::OrderedItem);
    assert(doc.blocks[8].kind == BlockKind::Table);

    auto standalone = dir / "story.azw3", combo = dir / "combo.mobi";
    auto records = kf8(jpeg, font);
    writeBook(standalone, records);
    checkKf8(standalone, font);
    // Some KF8 producers count only the HTML flow in the PalmDOC header.
    // The remaining text records still contain the stylesheet and font link.
    auto htmlOnlyLength = records;
    htmlOnlyLength[0].replace(4, 4, records[4], 16, 4);
    writeBook(navigation, htmlOnlyLength);
    checkKf8(navigation, font);
    htmlOnlyLength[1].pop_back();
    writeBook(navigation, htmlOnlyLength);
    assert(parseEbookMobi(navigation, &doc) == INK_ERR_PARSE);
    auto invalid = records;
    put(invalid[4], 16, UINT32_MAX);
    writeBook(navigation,invalid);
    assert(parseEbookMobi(navigation,&doc) == INK_ERR_PARSE);
    invalid = records;
    put(invalid[6], 20, UINT32_MAX);
    writeBook(navigation,invalid);
    assert(parseEbookMobi(navigation,&doc) == INK_ERR_PARSE);
    assert(doc.blocks.front().kind == BlockKind::Heading);
    Bytes latin = "<p>Caf\xe9 costs \x80" "3</p>";
    auto latinHeader = header(latin);
    put(latinHeader, 28, 1252);
    writeBook(navigation,{latinHeader,latin});
    assert(parseEbookMobi(navigation,&doc) == INK_OK);
    assert(doc.blocks.front().runs.front().text == "Café costs €3");
    Bytes classic = "Caf\xe9 and tea.\r\n\r\nEvening";
    writeBook(navigation, {header(classic).substr(0, 16), classic});
    assert(parseEbookMobi(navigation, &doc) == INK_OK);
    assert(doc.blocks.size() == 2 && doc.blocks[1].runs.front().text == "Evening");
    // The compound book shares the first part's resources. Section indexes
    // in the second header are relative to that header.
    std::vector<Bytes> both{header(body,6,2,exth(121,number(5)),1), body, jpeg, records[3], "BOUNDARY"};
    records[2] = records[3] = "padding";
    both.insert(both.end(), records.begin(), records.end());
    writeBook(combo, both);
    checkKf8(combo, font);

    Bytes visual = "<body><img recindex=1><img recindex=2></body>";
    auto pages = dir / "pages.kf8", fixed = dir / "fixed.prc";
    writeBook(pages, {header(visual,8), visual, jpeg, jpeg});
    writeBook(fixed, {header(body,6,2,exth(122,"true"),1), body, jpeg});
    assert(isMobiComicBook(pages) && isMobiComicBook(fixed));

    auto probe = dir / "probe.mobi";
    for (int version : {6,8}) {
        for (auto gap : {"&nbsp;", "&ensp;", "&#x2009;", "　", "\xc2\xa0", "\xe2\x80\x82"}) {
            Bytes book = Bytes("<body><img recindex=1>") + gap + "<img recindex=2></body>";
            writeBook(probe, {header(book,version), book, jpeg, jpeg});
            assert(isMobiComicBook(probe));
        }
        Bytes plain = "<body><p>Readable prose.</p></body>";
        writeBook(probe, {header(plain,version,2,exth(122,"true"),1), plain});
        assert(!isMobiComicBook(probe));
    }

    nlohmann::json opts = {{"fontPath", (dir / "body.cff").u8string()},
         {"pageWidth",480}, {"pageHeight",640}, {"fontSize",18}};
    auto extract = [&](const fs::path& input) {
        return ink_extract(input.u8string().c_str(), opts.dump().c_str(), dir.u8string().c_str(),
                           "extract", nullptr, nullptr, nullptr, nullptr);
    };
    auto output = dir / "result";
    auto convert = [&](const fs::path& input) {
        return ink_convert(input.u8string().c_str(), output.u8string().c_str(), opts.dump().c_str(),
                           "convert", nullptr, nullptr, nullptr, nullptr);
    };
    assert(convert(probe) == INK_OK && contents(output).find("%PDF") == 0);
    for (auto src : {path, standalone, combo, fixed, pages}) {
        assert(extract(src) == INK_OK);
        if (src != pages)
            assert(contents(dir / "source.json").find(src == standalone || src == combo
                         ? "Eastern hills" : "Chapter prose") != Bytes::npos);
        for (auto orientation : {"horizontal", "vertical-rtl"}) {
            opts["orientation"] = orientation;
            assert(convert(src) == INK_OK);
            assert(contents(output).find(isMobiComicBook(src) ? "PK" : "%PDF") == 0);
            opts["comicMode"] = !isMobiComicBook(src);
            assert(convert(src) == INK_OK);
            assert(contents(output).find(isMobiComicBook(src) ? "%PDF" : "PK") == 0);
            opts.erase("comicMode");
        }
    }
    auto drm = dir / "locked.mobi";
    put(both[5], 12, 1, 2);
    writeBook(drm, both);
    assert(extract(drm) == INK_ERR_DRM_PROTECTED);
    assert(convert(drm) == INK_ERR_DRM_PROTECTED);
    opts["comicMode"] = true;
    assert(convert(drm) == INK_ERR_DRM_PROTECTED);
    {
        CancelScope scope("book-cancel");
        ink_cancel("book-cancel");
        assert(parseEbookMobi(path, &doc) == INK_ERR_CANCELLED);
    }
    fs::remove_all(dir);
}
