#include <cassert>
#include <chrono>
#include <cmath>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <iterator>
#include <string>
#include <vector>

#include <mupdf/fitz.h>
#include <mupdf/pdf.h>
#include <nlohmann/json.hpp>

#include "docucraft/api.h"
#include "encode/jpeg.h"
#include "image/image_decoder.h"
#include "options.h"
#include "render/page_raster.h"
#include "util/zip_reader.h"
#include "util/zip_writer.h"

namespace fs = std::filesystem;

namespace {

void expect(bool value, const char* message) {
    if (value) return;
    std::cerr << "FAIL: " << message << '\n';
    std::exit(1);
}

struct TempDir {
    fs::path path = fs::temp_directory_path() /
        ("docucraft-page-order-" + std::to_string(
            std::chrono::steady_clock::now().time_since_epoch().count()));
    TempDir() { expect(fs::create_directory(path), "create temp dir"); }
    ~TempDir() { fs::remove_all(path); }
};

void writeFont(const fs::path& dst) {
    fz_context* ctx = fz_new_context(nullptr, nullptr, 0);
    expect(ctx != nullptr, "fz_new_context");
    int length = 0;
    const auto* bytes = fz_lookup_base14_font(ctx, "Helvetica", &length);
    expect(bytes != nullptr && length > 0, "base14 font");
    std::ofstream(dst, std::ios::binary).write(reinterpret_cast<const char*>(bytes), length);
    fz_drop_context(ctx);
}

#if DOCUCRAFT_HAS_COMIC
std::vector<uint8_t> solidJpeg(uint8_t gray, int width = 32, int height = 48) {
    docucraft::Bitmap8 bm;
    bm.width = width;
    bm.height = height;
    bm.pixels.assign((size_t)bm.width * bm.height, gray);
    std::vector<uint8_t> out;
    expect(docucraft::encodeJpegGray(bm, 95, &out) && !out.empty(), "encode solid jpeg");
    return out;
}

int meanGray(const std::vector<uint8_t>& jpeg) {
    docucraft::Bitmap8 bm;
    expect(docucraft::decodeToGrayOnWhite(jpeg.data(), jpeg.size(), &bm), "decode jpeg");
    uint64_t sum = 0;
    for (uint8_t p : bm.pixels) sum += p;
    return (int)(sum / bm.pixels.size());
}

void testArchiveLookupAfterListing() {
    TempDir temp;
    docucraft::ZipReader reader;
    for (int pass = 0; pass < 2; ++pass) {
        const auto path = temp.path / (std::to_string(pass) + ".zip");
        docucraft::ZipWriter zip;
        expect(zip.open(path), "open archive");
        for (int i = 0; i < 128; ++i) {
            const auto name = "Images/" + std::to_string(pass * 128 + i);
            expect(zip.addEntry(name, reinterpret_cast<const uint8_t*>(name.data()), name.size()),
                   "write archive entry");
        }
        expect(zip.close() && reader.open(path), "reopen reader");
        std::string data;
        if (pass) expect(!reader.readText("Images/0", &data), "discard previous directory");
        const auto names = reader.entries();
        expect(names.size() == 128, "list archive");
        for (int i = 127; i >= 0; --i) {
            expect(reader.readText("images\\" + std::to_string(pass * 128 + i), &data)
                   && data == names[i], "random lookup preserves path matching");
        }
        expect(reader.entries() == names, "preserve archive order after seeks");
    }
}

void testComicReversePages() {
    TempDir tmp;
    const fs::path input = tmp.path / "manga.cbz";
    {
        docucraft::ZipWriter zip;
        expect(zip.open(input), "open input cbz");
        const auto p1 = solidJpeg(40);
        const auto p2 = solidJpeg(120);
        const auto p3 = solidJpeg(200);
        expect(zip.addEntry("0001.jpg", p1.data(), p1.size()), "add p1");
        expect(zip.addEntry("0002.jpg", p2.data(), p2.size()), "add p2");
        expect(zip.addEntry("0003.jpg", p3.data(), p3.size()), "add p3");
        expect(zip.close(), "close input cbz");
    }

    // 1. Reversed passthrough
    {
        const fs::path out = tmp.path / "manga_rtl.cbz";
        nlohmann::json opts = {
            {"comicMode", true},
            {"comicSkipBlank", false},
            {"reversePages", true},
        };
        const auto st = ink_convert(input.u8string().c_str(), out.u8string().c_str(),
                                    opts.dump().c_str(), "comic-rtl", nullptr, nullptr, nullptr, nullptr);
        expect(st == INK_OK, "comic rtl convert ok");

        docucraft::ZipReader reader;
        expect(reader.open(out), "open rtl cbz");
        std::vector<uint8_t> b1, b2, b3, meta;
        expect(reader.read("0001.jpg", &b1), "read rtl 0001.jpg");
        expect(reader.read("0002.jpg", &b2), "read rtl 0002.jpg");
        expect(reader.read("0003.jpg", &b3), "read rtl 0003.jpg");
        expect(std::abs(meanGray(b1) - 200) <= 5, "rtl first output page is original last page");
        expect(std::abs(meanGray(b2) - 120) <= 5, "rtl middle output page is original middle page");
        expect(std::abs(meanGray(b3) - 40) <= 5, "rtl last output page is original first page");
        expect(reader.read("docucraft.json", &meta), "rtl cbz has docucraft.json metadata");
        auto j = nlohmann::json::parse(meta.begin(), meta.end());
        expect(j.value("reversePages", false) == true, "docucraft.json marks reversePages=true");
    }

    // 2. Reversed with re-encode (tone != 0)
    {
        const fs::path out = tmp.path / "manga_rtl_reencode.cbz";
        nlohmann::json opts = {
            {"comicMode", true},
            {"comicSkipBlank", false},
            {"comicTone", 1},
            {"reversePages", true},
        };
        const auto st = ink_convert(input.u8string().c_str(), out.u8string().c_str(),
                                    opts.dump().c_str(), "comic-rtl-re", nullptr, nullptr, nullptr, nullptr);
        expect(st == INK_OK, "comic rtl reencode convert ok");

        docucraft::ZipReader reader;
        expect(reader.open(out), "open rtl reencode cbz");
        std::vector<uint8_t> b1, b3, meta;
        expect(reader.read("0001.jpg", &b1), "read rtl-re 0001.jpg");
        expect(reader.read("0003.jpg", &b3), "read rtl-re 0003.jpg");
        expect(meanGray(b1) > meanGray(b3) + 80, "rtl reencode keeps reversed order");
        expect(reader.read("docucraft.json", &meta), "rtl reencode has docucraft.json");
    }

    // 3. Forward (LTR): keeps order and omits docucraft.json
    {
        const fs::path out = tmp.path / "manga_ltr.cbz";
        nlohmann::json opts = {
            {"comicMode", true},
            {"comicSkipBlank", false},
            {"reversePages", false},
        };
        const auto st = ink_convert(input.u8string().c_str(), out.u8string().c_str(),
                                    opts.dump().c_str(), "comic-ltr", nullptr, nullptr, nullptr, nullptr);
        expect(st == INK_OK, "comic ltr convert ok");

        docucraft::ZipReader reader;
        expect(reader.open(out), "open ltr cbz");
        std::vector<uint8_t> b1, b3, meta;
        expect(reader.read("0001.jpg", &b1), "read ltr 0001.jpg");
        expect(reader.read("0003.jpg", &b3), "read ltr 0003.jpg");
        expect(std::abs(meanGray(b1) - 40) <= 5, "ltr first output page is original first page");
        expect(std::abs(meanGray(b3) - 200) <= 5, "ltr last output page is original last page");
        expect(!reader.read("docucraft.json", &meta), "ltr cbz has no docucraft.json");
    }
}
#endif

// 40 paragraphs and a body font in `dir`: several 480×640 pages of text.
fs::path writeStory(const fs::path& dir) {
    writeFont(dir / "body.cff");
    const fs::path input = dir / "story.txt";
    std::ofstream text(input);
    for (int i = 0; i < 40; ++i)
        text << "Vertical reverse manifest test paragraph " << i + 1 << ".\n\n";
    return input;
}

nlohmann::json storyOptions(const fs::path& dir, bool reverse) {
    return {
        {"fontPath", (dir / "body.cff").u8string()},
        {"pageWidth", 480},
        {"pageHeight", 640},
        {"preset", "publish"},
        {"fontSize", 20},
        {"drawRuling", false},
        {"reversePages", reverse},
    };
}

void testPdfManifestReversePages() {
    TempDir tmp;
    const fs::path input = writeStory(tmp.path);

    auto runAndReadManifest = [&](bool reverse, const char* name) {
        const fs::path out = tmp.path / (std::string(name) + ".pdf");
        const fs::path pages = tmp.path / (std::string(name) + "_pages");
        fs::create_directory(pages);
        nlohmann::json opts = storyOptions(tmp.path, reverse);
        opts["pageImageDir"] = pages.u8string();
        const auto st = ink_convert(input.u8string().c_str(), out.u8string().c_str(),
                                    opts.dump().c_str(), name, nullptr, nullptr, nullptr, nullptr);
        expect(st == INK_OK, "pdf convert ok");
        fs::path manifestPath;
        for (const auto& entry : fs::directory_iterator(pages)) {
            if (entry.is_directory() && fs::exists(entry.path() / "manifest.json")) {
                manifestPath = entry.path() / "manifest.json";
                break;
            }
        }
        expect(!manifestPath.empty(), "manifest.json exists");
        std::ifstream in(manifestPath);
        return nlohmann::json::parse(in);
    };

    const auto rev = runAndReadManifest(true, "pdf_rev");
    expect(rev.value("reversePages", false) == true, "reversed pdf manifest has reversePages=true");
    const auto fwd = runAndReadManifest(false, "pdf_fwd");
    expect(!fwd.contains("reversePages") || fwd.value("reversePages", false) == false,
           "forward pdf manifest does not mark reversePages=true");
}

struct PdfPage {
    std::string label;   // MuPDF fz_page_label
    int gray = 0;        // mean of the page rendered grey at 72 dpi
    int width = 0;       // points
    int height = 0;
};

struct PdfPages {
    bool catalogHasLabels = false;
    std::vector<PdfPage> pages;   // physical order
};

PdfPages readPdfPages(const fs::path& path) {
    PdfPages out;
    fz_context* ctx = fz_new_context(nullptr, nullptr, 0);
    expect(ctx != nullptr, "fz_new_context");
    fz_register_document_handlers(ctx);
    fz_document* doc = fz_open_document(ctx, path.u8string().c_str());
    pdf_document* pdf = pdf_specifics(ctx, doc);
    expect(pdf != nullptr, "output is a PDF");
    out.catalogHasLabels = pdf_dict_getl(ctx, pdf_trailer(ctx, pdf), PDF_NAME(Root),
                                         PDF_NAME(PageLabels), nullptr) != nullptr;
    const int count = fz_count_pages(ctx, doc);
    for (int i = 0; i < count; ++i) {
        fz_page* page = fz_load_page(ctx, doc, i);
        PdfPage info;
        char buf[32];
        info.label = fz_page_label(ctx, page, buf, (int)sizeof buf);
        const fz_rect box = fz_bound_page(ctx, page);
        info.width = (int)std::lround(box.x1 - box.x0);
        info.height = (int)std::lround(box.y1 - box.y0);
        fz_pixmap* pix = fz_new_pixmap_from_page(ctx, page, fz_identity, fz_device_gray(ctx), 0);
        uint64_t sum = 0;
        for (int y = 0; y < pix->h; ++y)
            for (int x = 0; x < pix->w; ++x) sum += pix->samples[(size_t)y * pix->stride + x];
        info.gray = pix->w > 0 && pix->h > 0 ? (int)(sum / ((uint64_t)pix->w * pix->h)) : 0;
        fz_drop_pixmap(ctx, pix);
        fz_drop_page(ctx, page);
        out.pages.push_back(std::move(info));
    }
    fz_drop_document(ctx, doc);
    fz_drop_context(ctx);
    return out;
}

// The one page image folder a conversion published under `pages`.
fs::path pageImageFolder(const fs::path& pages) {
    for (const auto& entry : fs::directory_iterator(pages))
        if (entry.is_directory() && fs::exists(entry.path() / "manifest.json")) return entry.path();
    expect(false, "page image folder with manifest.json");
    return {};
}

// Supernote's document reader shows a PDF page label as "label (n / total)".
// A reversed PDF labels every page with its reading-order number, so the
// last physical page, where the book starts, reads "1 (N / N)".
void testPdfPageLabelsFollowReadingOrder() {
    TempDir tmp;
    const fs::path input = writeStory(tmp.path);
    auto convert = [&](bool reverse, const char* name) {
        const fs::path out = tmp.path / (std::string(name) + ".pdf");
        const auto st = ink_convert(input.u8string().c_str(), out.u8string().c_str(),
                                    storyOptions(tmp.path, reverse).dump().c_str(), name,
                                    nullptr, nullptr, nullptr, nullptr);
        expect(st == INK_OK, "labelled pdf convert ok");
        return readPdfPages(out);
    };

    const auto rev = convert(true, "labels_rev");
    const int n = (int)rev.pages.size();
    expect(n >= 2, "story fills several pages");
    expect(rev.catalogHasLabels, "reversed pdf writes /PageLabels");
    for (int i = 0; i < n; ++i)
        expect(rev.pages[(size_t)i].label == std::to_string(n - i),
               "reversed page i is labelled n - i, the last one 1");

    const auto fwd = convert(false, "labels_fwd");
    expect(!fwd.catalogHasLabels, "forward pdf writes no /PageLabels");
}

#if DOCUCRAFT_HAS_COMIC
std::vector<uint8_t> readBytes(const fs::path& path) {
    std::ifstream in(path, std::ios::binary);
    const std::vector<char> raw((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
    return std::vector<uint8_t>(raw.begin(), raw.end());
}

// A comic converted to a .pdf path comes out as a PDF: one page per finished
// image, sized to it. Read right to left (reversePages), the pages run last to
// first with reading-order labels, and the page images follow the PDF pages.
void testComicPdfReversePages() {
    TempDir tmp;
    const fs::path input = tmp.path / "manga.cbz";
    {
        docucraft::ZipWriter zip;
        expect(zip.open(input), "open input cbz");
        const auto p1 = solidJpeg(40);
        const auto p2 = solidJpeg(120, 64, 48);   // a double page
        const auto p3 = solidJpeg(200);
        expect(zip.addEntry("0001.jpg", p1.data(), p1.size()) &&
               zip.addEntry("0002.jpg", p2.data(), p2.size()) &&
               zip.addEntry("0003.jpg", p3.data(), p3.size()), "add comic pages");
        expect(zip.close(), "close input cbz");
    }
    auto convert = [&](const char* name, bool reverse, const fs::path& pages) {
        const fs::path out = tmp.path / name;
        nlohmann::json opts = {
            {"comicMode", true},
            {"comicSkipBlank", false},
            {"reversePages", reverse},
        };
        if (!pages.empty()) opts["pageImageDir"] = pages.u8string();
        const auto st = ink_convert(input.u8string().c_str(), out.u8string().c_str(),
                                    opts.dump().c_str(), name, nullptr, nullptr, nullptr, nullptr);
        expect(st == INK_OK, "comic convert ok");
        return out;
    };

    const fs::path pages = tmp.path / "pages";
    fs::create_directory(pages);
    const auto rev = readPdfPages(convert("manga_rtl.pdf", true, pages));
    expect(rev.pages.size() == 3, "reversed comic pdf has three pages");
    expect(rev.catalogHasLabels, "reversed comic pdf writes /PageLabels");
    const int grays[] = {200, 120, 40};
    const int widths[] = {32, 64, 32};
    for (size_t i = 0; i < rev.pages.size() && i < 3; ++i) {
        const auto& page = rev.pages[i];
        expect(std::abs(page.gray - grays[i]) <= 6, "reversed comic pdf runs last to first");
        expect(page.width == widths[i] && page.height == 48, "comic pdf page takes its image size");
        expect(page.label == std::to_string(3 - i), "comic pdf labels count down to 1");
    }

    const fs::path folder = pageImageFolder(pages);
    std::ifstream manifestFile(folder / "manifest.json");
    const auto manifest = nlohmann::json::parse(manifestFile);
    expect(manifest.value("reversePages", false), "comic page images are marked reversed");
    expect(manifest.value("sheetCount", 0) == 3, "comic page images count every page");
    expect(manifest.value("leafSizesVary", false), "comic page images flag mixed sizes");
    expect(manifest.value("leafWidth", 0) == 32 && manifest.value("leafHeight", 0) == 48,
           "page image size is the most common one");
    expect(std::abs(meanGray(readBytes(folder / "p0001.jpg")) - 200) <= 6,
           "first page image shows the first pdf page");
    expect(std::abs(meanGray(readBytes(folder / "p0003.jpg")) - 40) <= 6,
           "last page image shows the last pdf page");

    const auto fwd = readPdfPages(convert("manga_ltr.pdf", false, {}));
    expect(fwd.pages.size() == 3 && std::abs(fwd.pages[0].gray - 40) <= 6,
           "forward comic pdf keeps the source order");
    expect(!fwd.catalogHasLabels, "forward comic pdf writes no /PageLabels");

    // Identical options to a CBZ and then a PDF: the cached CBZ is not
    // copied in as the PDF.
    convert("again.cbz", true, {});
    const auto again = readBytes(convert("again.pdf", true, {}));
    expect(again.size() > 4 && std::string(again.begin(), again.begin() + 4) == "%PDF",
           "a cached cbz is not reused for pdf output");
}
#endif

}  // namespace

int main() {
    for (const auto& preset : {"publish", ""}) {
        docucraft::Options opts;
        std::string error;
        nlohmann::json config = {{"preset", preset}, {"pageWidth", 1920}, {"pageHeight", 2560},
            {"marginLeftU", 3.5}, {"marginTopU", 1.5}, {"marginRightU", 0}, {"marginBottomU", 0}};
        expect(docucraft::parseOptions(config.dump(), &opts, &error), "parse custom margins");
        expect(opts.marginLeft == 35 && opts.marginTop == 15 && opts.marginRight == 0 && opts.marginBottom == 0,
               "explicit narrow and zero margins override preset defaults");
    }
    {
        docucraft::Options opts;
        std::string error;
        expect(docucraft::parseOptions(R"({"preset":"note","pageWidth":1000,"pageHeight":1400,"noteSide":"left","notePercent":30,"noteGap":2})", &opts, &error), "parse note");
        expect(opts.marginLeft == 320 && opts.marginBottom < 200, "left note area plus gap replaces bottom reservation");
    }
    using docucraft::outputPageIndex0;
    expect(outputPageIndex0(0, 5, false) == 0, "forward keeps first page");
    expect(outputPageIndex0(4, 5, false) == 4, "forward keeps last page");
    expect(outputPageIndex0(0, 5, true) == 4, "reverse sends first page last");
    expect(outputPageIndex0(4, 5, true) == 0, "reverse sends last page first");
    expect(outputPageIndex0(2, 5, true) == 2, "reverse keeps the middle of odd counts");
    expect(outputPageIndex0(0, 1, true) == 0, "single page is unchanged");
    expect(outputPageIndex0(outputPageIndex0(3, 8, true), 8, true) == 3,
           "reverse is an involution");
#if DOCUCRAFT_HAS_COMIC
    testArchiveLookupAfterListing();
    testComicReversePages();
#endif
    testPdfManifestReversePages();
    testPdfPageLabelsFollowReadingOrder();
#if DOCUCRAFT_HAS_COMIC
    testComicPdfReversePages();
#endif
    std::cout << "page order regression passed\n";
    return 0;
}
