#include "docucraft/api.h"
#include "encode/jpeg.h"
#include "options.h"
#include "parser/epub_parser.h"
#include "render/document_preview.h"
#include "render/page_raster.h"
#if DOCUCRAFT_HAS_COMIC
#include "util/zip_writer.h"
#endif

#include <mupdf/fitz.h>
#include <mupdf/pdf.h>
#include <nlohmann/json.hpp>

#include <algorithm>
#include <cassert>
#include <climits>
#include <chrono>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <string>
#include <vector>

namespace fs = std::filesystem;
using nlohmann::json;
using namespace docucraft;

namespace {
using Pixels = std::vector<uint8_t>;
constexpr int W = 480, H = 640;

fs::path tempDir(const char* tag) {
    return fs::temp_directory_path() /
        (std::string("docucraft-preview-") + tag + "-" +
         std::to_string(std::chrono::steady_clock::now().time_since_epoch().count()));
}

fs::path gFontDir;
fs::path gFont;

void writeFont() {
    gFontDir = tempDir("font");
    assert(fs::create_directory(gFontDir));
    gFont = gFontDir / "han.ttf";
    fz_context* ctx = fz_new_context(nullptr, nullptr, 0);
    assert(ctx);
    int length = 0, index = 0;
    const unsigned char* bytes = fz_lookup_cjk_font(ctx, FZ_ADOBE_GB, &length, &index);
    assert(bytes && length > 0);
    std::ofstream(gFont, std::ios::binary).write(reinterpret_cast<const char*>(bytes), length);
    fz_drop_context(ctx);
}

const std::string kMarkdown = [] {
    std::string text = "# 封面\n\n书名\n\n# 第一章\n\n";
    for (int i = 0; i < 600; ++i) text += "字";
    return text + "\n";
}();

struct Fixture {
    fs::path dir = tempDir("doc");
    json opts;
    Fixture() {
        assert(fs::create_directory(dir));
        opts = {{"fontPath", gFont.u8string()}, {"pageWidth", W}, {"pageHeight", H},
                {"fontSize", 20}, {"marginTop", 24}, {"marginBottom", 24},
                {"marginLeft", 24}, {"marginRight", 24}, {"drawRuling", false},
                {"threadCount", 1}, {"ocrCacheDir", (dir / "ocr").u8string()}};
    }
    ~Fixture() { fs::remove_all(dir); }

    fs::path write(const char* name, const std::string& text) const {
        const fs::path path = dir / name;
        std::ofstream(path, std::ios::binary | std::ios::trunc) << text;
        return path;
    }

    fs::path pdf() const {
        std::string text;
        for (int i = 0; i < 40; ++i)
            text += "第" + std::to_string(i + 1) +
                    "段。潮间带的清晨，海风翻开了记录本。我们沿着退潮留下的水线寻找标记。\n\n";
        const auto source = write("long.txt", text);
        const fs::path out = dir / "long.pdf";
        assert(ink_convert(source.u8string().c_str(), out.u8string().c_str(), opts.dump().c_str(),
                           "make-pdf", nullptr, nullptr, nullptr, nullptr) == INK_OK);
        return out;
    }
};

json outline(const fs::path& input, const json& opts) {
    char* out = nullptr;
    assert(ink_preview_outline(input.u8string().c_str(), opts.dump().c_str(), "outline", &out) ==
           INK_OK);
    assert(out);
    json j = json::parse(out);
    ink_free(out);
    return j;
}

ink_status_t render(const fs::path& input, const json& opts, int unit, int index, int* count,
                    Pixels* image = nullptr) {
    constexpr size_t stride = W + 7;
    Pixels rows(stride * H, 99);
    const auto status = ink_preview_page(input.u8string().c_str(), opts.dump().c_str(), "page",
                                         unit, index, W, H, rows.data(), stride, count);
    if (image) {
        image->clear();
        for (int y = 0; y < H; ++y) {
            auto row = rows.begin() + (long)(y * stride);
            image->insert(image->end(), row, row + W);
            assert(std::all_of(row + W, row + (long)stride, [](uint8_t c) { return c == 99; }));
        }
    }
    return status;
}

Pixels page(const fs::path& input, const json& opts, int unit, int index, int* count) {
    Pixels image;
    assert(render(input, opts, unit, index, count, &image) == INK_OK);
    return image;
}

int dark(const Pixels& p) {
    return (int)std::count_if(p.begin(), p.end(), [](uint8_t v) { return v < 150; });
}

int dark(const Pixels& p, int x0, int y0, int x1, int y1) {
    int n = 0;
    for (int y = y0; y < y1; ++y)
        for (int x = x0; x < x1; ++x) n += p[(size_t)y * W + x] < 150;
    return n;
}

void assertSheet(const Pixels& p) {
    assert(dark(p, 0, 0, W, H / 4 - 4) == 0 && dark(p, 0, H * 3 / 4 + 4, W, H) == 0);
    assert(dark(p, 0, H / 4, W / 2, H * 3 / 4) > 100);
    assert(dark(p, W / 2, H / 4, W, H * 3 / 4) > 100);
}

int pdfPageCount(const fs::path& path) {
    fz_context* ctx = fz_new_context(nullptr, nullptr, 0);
    assert(ctx);
    fz_register_document_handlers(ctx);
    fz_document* doc = fz_open_document(ctx, path.u8string().c_str());
    const int count = fz_count_pages(ctx, doc);
    fz_drop_document(ctx, doc);
    fz_drop_context(ctx);
    return count;
}

int parses() { return PreviewCache::instance().parseCount(); }

void markdownHeadingsFlowAcrossPreviewPages() {
    Fixture f;
    for (const char* name : {"short.md", "short.markdown"}) {
        const auto input = f.write(name, "前言\n\n# 一\n\n正文\n\n## 二\n\n正文\n\n### 三\n\n正文\n\n# 四\n\n结尾\n");
        const auto pdf = f.dir / "short.pdf";
        assert(ink_convert(input.u8string().c_str(), pdf.u8string().c_str(), f.opts.dump().c_str(),
                           "headings", nullptr, nullptr, nullptr, nullptr) == INK_OK);
        assert(pdfPageCount(pdf) == 1);
        const auto units = outline(input, f.opts).at("units");
        assert(units.size() == 1 && units[0].at("chars") == 14);
        int count = 0;
        assert(dark(page(input, f.opts, 0, 0, &count)) > 500 && count == 1);
    }
}

void textSectionsReportOwnChars() {
    Fixture f;
    const auto j = outline(f.write("book.txt", "Part One\n\n书名\n\nPart Two\n\n" +
                                   std::string(600, 'a')), f.opts);
    assert(j.at("kind") == "sections");
    const auto& units = j.at("units");
    assert(units.size() == 2);
    assert(units[0].at("title") == "Part One" && units[1].at("title") == "Part Two");
    assert(units[0].at("level") == 1 && units[1].at("level") == 1);
    assert(units[0].at("chars").get<int>() < 500);
    assert(units[1].at("chars").get<int>() >= 600);
}

void pdfReportsSourcePages() {
    Fixture f;
    const auto pdf = f.pdf();
    const int pages = pdfPageCount(pdf);
    assert(pages >= 2);
    for (const char* mode : {"raster", "reflow"}) {
        auto opts = f.opts;
        opts["pdfMode"] = mode;
        const auto j = outline(pdf, opts);
        assert(j.at("kind") == "pages");
        assert((int)j.at("units").size() == pages);
    }
}

void formalSessionSurvivesPreview() {
    Fixture f;
    const auto input = f.write("story.txt", "Coastal field notes.\n\nThe tide turns as the fog lifts.\n");
    const auto output = f.dir / "story.pdf";
    auto convert = [&](bool* reused) {
        *reused = false;
        auto log = [](int, const char*, const char* msg, void* flag) {
            if (std::string(msg).find("reused previous output (identical options)") != std::string::npos)
                *static_cast<bool*>(flag) = true;
        };
        return ink_convert(input.u8string().c_str(), output.u8string().c_str(), f.opts.dump().c_str(),
                           "formal", nullptr, nullptr, log, reused);
    };
    bool reused = false;
    assert(convert(&reused) == INK_OK && !reused);
    const auto other = f.write("other.md", kMarkdown);
    assert(outline(other, f.opts).at("units").size() == 1);
    int count = 0;
    page(other, f.opts, 0, 0, &count);
    assert(convert(&reused) == INK_OK && reused);
}

void releaseIsIdempotent() {
    Fixture f;
    const auto md = f.write("book.md", kMarkdown);
    assert(outline(md, f.opts).at("units").size() == 1);
    ink_preview_release();
    ink_preview_release();
    assert(outline(md, f.opts).at("units").size() == 1);
}

void markdownPagesRenderInk() {
    Fixture f;
    int count = 0;
    const auto p = page(f.write("book.md", kMarkdown), f.opts, 0, 0, &count);
    assert(count > 1);
    assert(dark(page(f.dir / "book.md", f.opts, 0, count - 1, &count)) > 0);
    assert(dark(p) > 500);
}

void outOfRangePageKeepsCount() {
    Fixture f;
    const auto md = f.write("book.md", kMarkdown);
    int count = 0;
    page(md, f.opts, 0, 0, &count);
    assert(count >= 1);
    int again = -1;
    assert(render(md, f.opts, 0, count, &again) == INK_ERR_INVALID_OPTIONS);
    assert(again == count);
    assert(render(md, f.opts, 0, -1, &again) == INK_ERR_INVALID_OPTIONS && again == count);
    assert(render(md, f.opts, 1, 0, &again) == INK_ERR_INVALID_OPTIONS && again == 0);
}

void layoutChangeReusesParse() {
    Fixture f;
    const auto md = f.write("book.md", kMarkdown);
    ink_preview_release();
    const int before = parses();
    auto small = f.opts, large = f.opts;
    small["fontSize"] = 44;
    large["fontSize"] = 60;
    int a = 0, b = 0;
    const auto first = page(md, small, 0, 0, &a);
    const auto second = page(md, large, 0, 0, &b);
    assert(parses() == before + 1);
    assert(first != second && b > a);
}

void replacedFileInvalidatesCache() {
    Fixture f;
    const auto md = f.write("book.md", kMarkdown);
    int count = 0;
    const auto original = page(md, f.opts, 0, 0, &count);
    const int before = parses();
    std::string replaced = "# 封面\n\n书名\n\n# 第一章\n\n";
    for (int i = 0; i < 200; ++i) replaced += "永远";
    f.write("book.md", replaced + "\n\n后记。\n");
    const auto updated = page(md, f.opts, 0, 0, &count);
    assert(updated != original);
    assert(parses() == before + 1);
}

void cancelledRequestStoresNothing() {
    Fixture f;
    const auto md = f.write("book.md", kMarkdown);
    const int before = parses();
    ink_cancel("stop-outline");
    char* json = nullptr;
    assert(ink_preview_outline(md.u8string().c_str(), f.opts.dump().c_str(), "stop-outline", &json) ==
           INK_ERR_CANCELLED);
    assert(!json);
    ink_cancel("stop-page");
    Pixels rows(W * H);
    int count = -1;
    assert(ink_preview_page(md.u8string().c_str(), f.opts.dump().c_str(), "stop-page", 0, 0, W, H,
                            rows.data(), W, &count) == INK_ERR_CANCELLED);
    assert(count == 0 && parses() == before);
    page(md, f.opts, 0, 0, &count);
    assert(count >= 1 && parses() == before + 1);
}

void ocrPlanReadsFormalThenComputesPreview() {
    Options opts;
    std::string error;
    assert(parseOptions(R"({"pdfOcr":true,"ocrCacheDir":"/formal","previewOcrCacheDir":"/preview"})",
                        &opts, &error));
    assert(opts.previewOcrCacheDir == "/preview");
    auto plan = previewOcrPlan(opts, "doc|1|2", 3);
    assert(plan.size() == 2);
    assert(!plan[0].compute && plan[0].cacheDir == fs::u8path("/formal"));
    assert(plan[0].pages == std::vector<int>{3} && plan[0].identity == "doc|1|2");
    assert(plan[1].compute && plan[1].cacheDir == fs::u8path("/preview"));
    assert(plan[1].pages == std::vector<int>{3} && plan[1].identity == "doc|1|2");
    opts.pdfOcr = false;
    plan = previewOcrPlan(opts, "doc|1|2", 3);
    assert(plan.size() == 1 && !plan[0].compute && plan[0].cacheDir == fs::u8path("/formal"));
}

void textlessPdfPageReportsZero() {
    Fixture f;
    const fs::path blank = f.dir / "blank.pdf";
    fz_context* ctx = fz_new_context(nullptr, nullptr, 0);
    assert(ctx);
    pdf_document* doc = pdf_create_document(ctx);
    pdf_obj* resources = pdf_new_dict(ctx, doc, 1);
    fz_buffer* contents = fz_new_buffer(ctx, 1);
    pdf_obj* pageObj = pdf_add_page(ctx, doc, fz_make_rect(0, 0, 595, 842), 0, resources, contents);
    pdf_insert_page(ctx, doc, -1, pageObj);
    pdf_save_document(ctx, doc, blank.u8string().c_str(), nullptr);
    pdf_drop_obj(ctx, pageObj);
    fz_drop_buffer(ctx, contents);
    pdf_drop_obj(ctx, resources);
    pdf_drop_document(ctx, doc);
    fz_drop_context(ctx);

    auto opts = f.opts;
    opts["pdfMode"] = "reflow";
    opts["pdfOcr"] = false;
    assert(outline(blank, opts).at("units").size() == 1);
    int count = -1;
    assert(render(blank, opts, 0, 0, &count) == INK_OK);
    assert(count == 0);
}

void rasterUnitsDiffer() {
    Fixture f;
    const auto pdf = f.pdf();
    auto opts = f.opts;
    opts["pdfMode"] = "raster";
    int first = 0, second = 0;
    const auto a = page(pdf, opts, 0, 0, &first);
    const auto b = page(pdf, opts, 1, 0, &second);
    assert(first >= 1 && second >= 1);
    assert(a != b && dark(a) > 100 && dark(b) > 100);
    opts["pdfTrim"] = false;
    const auto full = page(pdf, opts, 0, 0, &first);
    assert(first == 1 && dark(full) > 100 && full != a);
    opts["pdfTrim"] = true;
    assert(page(pdf, opts, 0, 0, &first) == a);
    opts["pdfTrim"] = false;
    assert(page(pdf, opts, 0, 0, &first) == full);
}

void rasterSpreadPreviewsSheets() {
    Fixture f;
    const auto pdf = f.pdf();
    const int pages = pdfPageCount(pdf);
    assert(pages >= 3);
    auto opts = f.opts;
    opts["pdfMode"] = "raster";
    opts["splitLandscape"] = true;
    const auto j = outline(pdf, opts);
    assert(j.at("kind") == "pages");
    assert((int)j.at("units").size() == (pages + 1) / 2);
    assert(j.at("pagesPerUnit") == 2 && j.at("sourcePages") == pages);
    int count = 0;
    const auto first = page(pdf, opts, 0, 0, &count);
    assert(count == 1);
    assert(dark(first, 0, 0, W/2, H) > 100 && dark(first, W/2, 0, W, H) > 100);
    const auto second = page(pdf, opts, 1, 0, &count);
    assert(count == 1 && second != first);
    opts["pdfTrim"] = false;
    opts["marginLeftU"] = opts["marginRightU"] = 13.4;
    const auto normal = page(pdf, opts, 0, 0, &count);
    opts["marginLeftU"] = opts["marginRightU"] = 0;
    opts["marginTopU"] = opts["marginBottomU"] = 0;
    const auto untrimmed = page(pdf, opts, 0, 0, &count);
    assert(untrimmed != normal);
    assert(dark(untrimmed, 0, 0, 5, H) > 0 && dark(untrimmed, W-5, 0, W, H) > 0);
    opts["pdfTrim"] = true;
    opts["pdfHeaderCutPercent"] = opts["pdfFooterCutPercent"] = 0;
    opts["marginTopU"] = opts["marginBottomU"] = 30;
    const auto tight = page(pdf, opts, 0, 0, &count);
    assert(dark(tight, 0, 0, 5, H) > 0 && dark(tight, W-5, 0, W, H) > 0);
    opts["marginLeftU"] = opts["marginRightU"] = 13.4;
    const auto spaced = page(pdf, opts, 0, 0, &count);
    assert(dark(spaced, 0, 0, 6, H) == 0 && dark(spaced, W-6, 0, W, H) == 0);
    opts["pdfMode"] = "reflow";
    opts["splitLandscape"] = false;
    opts["preset"] = "note";
    page(pdf, opts, 0, 0, &count);
    page(pdf, opts, 1, 0, &count);
    const int loaded = parses();
    opts["noteGap"] = 2;
    page(pdf, opts, 0, 0, &count);
    page(pdf, opts, 1, 0, &count);
    assert(parses() == loaded);
}

void reflowSpreadPreviewsSheets() {
    Fixture f;
    std::string text = "# 第一章\n\n";
    for (int i = 0; i < 2400; ++i) text += "字";
    const auto md = f.write("spread.md", text + "\n");
    int leaves = 0, sheets = 0;
    page(md, f.opts, 0, 0, &leaves);
    auto opts = f.opts;
    opts["splitLandscape"] = true;
    const auto sheet = page(md, opts, 0, 0, &sheets);
    assert(leaves >= 3);
    assert(sheets == (leaves + 1) / 2);
    assertSheet(sheet);
    auto progress = opts;
    progress["footerProgress"] = true;
    const auto firstSheet = page(md, progress, 0, 0, &sheets);
    const auto secondSheet = page(md, progress, 0, 1, &sheets);
    const int band = W * (3 * H / 4 - 12);
    assert(!std::equal(firstSheet.begin() + band, firstSheet.begin() + band + W * 12,
                       secondSheet.begin() + band));
    opts["marginLeft"] = opts["marginRight"] = 40;
    auto narrow = opts;
    narrow["pageWidth"] = 384;
    int narrowSheets = 0;
    const auto expected = page(md, narrow, 0, 0, &narrowSheets);
    opts["spreadGap"] = -20;
    assert(page(md, opts, 0, 0, &sheets) == expected);
    assert(sheets == narrowSheets);
    opts["spreadLeftOnTop"] = true;
    assert(page(md, opts, 0, 0, &sheets) == expected);
    const auto out = f.dir / "narrow.pdf";
    const auto images = f.dir / "images";
    opts["pageImageDir"] = images.u8string();
    assert(ink_convert(md.u8string().c_str(), out.u8string().c_str(), opts.dump().c_str(),
                       "narrow", nullptr, nullptr, nullptr, nullptr) == INK_OK);
    assert(pdfPageCount(out) == narrowSheets);
    const auto manifest = json::parse(std::ifstream(fs::directory_iterator(images)->path() / "manifest.json"));
    assert(manifest.at("leafWidth") == 384 && manifest.value("spreadGap", 0) == 0);
}

void notePreviewWindow() {
    Fixture f;
    std::string text;
    for (int i = 0; i < 300; ++i) text += std::to_string(i) + " 测试笔记区域分页和间隙。\n\n";
    const auto md = f.write("window.md", text);
    auto opts = f.opts;
    opts["preset"] = "note";
    opts["noteSide"] = "right";
    int count = 0;
    auto window = opts;
    window["previewNoteWindow"] = true;
    const auto middle = page(md, window, 0, 8, &count);
    assert(count == INT_MAX);
    const auto next = page(md, window, 0, 9, &count);
    assert(count == INT_MAX && next != middle);
    assert(page(md, opts, 0, 8, &count) == middle && count > 14 && count < INT_MAX);
    assert(page(md, opts, 0, 9, &count) == next);
    const int last = count - 1;
    ink_preview_release();
    assert(dark(page(md, window, 0, last, &count)) > 0 && count == last + 1);
    assert(dark(page(md, window, 0, 0, &count)) > 0 && count == INT_MAX);
}

void noteRegionsAndSpreadExport() {
    Fixture f;
    auto opts = f.opts;
    const auto input = f.write("notes.md", kMarkdown);
    opts["preset"] = "note";
    opts["notePercent"] = 25;
    opts["noteGap"] = 2;
    int count = 0;
    for (std::string side : {"left", "right", "top", "bottom"}) {
        opts["noteSide"] = side;
        const auto pixels = page(input, opts, 0, 0, &count);
        const bool stacked = side == "top" || side == "bottom";
        const bool before = side == "top" || side == "left";
        const int extent = stacked ? H : W;
        auto ink = [&](int a, int b) {
            return stacked ? dark(pixels, 0, a, W, b) : dark(pixels, a, 0, b, H);
        };
        const int divider = before ? extent / 4 : extent * 3 / 4;
        assert(ink(divider - 2, divider + 2) >= (stacked ? W : H));
        assert((before ? ink(0, divider - 2) : ink(divider + 2, extent)) == 0);
        assert((before ? ink(divider + 2, extent) : ink(0, divider - 2)) > 100);
    }

    const auto pdf = f.pdf();
    for (bool raster : {false, true}) {
        opts = f.opts;
        opts["splitLandscape"] = true;
        opts["pdfMode"] = raster ? "raster" : "reflow";
        for (int gap : {-10, 10}) {
            opts["spreadGap"] = gap;
            opts["spreadLeftOnTop"] = gap < 0;
            const auto out = f.dir / "sheet.pdf";
            const auto source = raster ? pdf : input;
            assert(ink_convert(source.u8string().c_str(), out.u8string().c_str(), opts.dump().c_str(),
                               "spread-export", nullptr, nullptr, nullptr, nullptr) == INK_OK);
            fz_context* ctx = fz_new_context(nullptr, nullptr, 0);
            fz_register_document_handlers(ctx);
            auto* doc = fz_open_document(ctx, out.u8string().c_str());
            auto* first = fz_load_page(ctx, doc, 0);
            const auto box = fz_bound_page(ctx, first);
            assert(box.y1 - box.y0 == H);
            if (raster) {
                int fitted[2]{};
                Pixels preview(W * H);
                assert(previewPage(source.u8string().c_str(), opts.dump().c_str(), "bounds",
                    0, 0, W, H, preview.data(), W, &count, nullptr, fitted) == INK_OK);
                assert(std::abs(fitted[0] - fitted[1] * (box.x1-box.x0) / H) < 2);
            } else {
                const int width = gap < 0 ? 2 * 432 : 2 * W + 48;
                assert(box.x1 - box.x0 == width);
            }
            fz_drop_page(ctx, first);
            fz_drop_document(ctx, doc);
            fz_drop_context(ctx);
            std::ifstream stream(out, std::ios::binary);
            std::string bytes((std::istreambuf_iterator<char>(stream)), {});
            const auto l = bytes.find("/ImL Do"), r = bytes.find("/ImR Do");
            assert(l != std::string::npos && r != std::string::npos);
            assert((l > r) == (gap < 0));
        }
    }
}

void bilingualJsonLayoutsDiffer() {
    Fixture f;
    const json doc = {{"title", "Tide"}, {"blocks", json::array({
        {{"kind", "h1"}, {"src", "Low tide"}, {"dst", "潮间带"}},
        {{"kind", "p"}, {"src", "Before sunrise the sea breeze turned a page in my notebook."},
         {"dst", "天还没亮，海风已经翻开了记录本。"}},
        {{"kind", "p"}, {"src", "We followed the waterline to find the markers."},
         {"dst", "我们沿着水线寻找标记。"}}})}};
    const auto input = f.write("chapter.bilingual.json", doc.dump());
    assert(outline(input, f.opts).at("units").size() == 1);
    auto columns = f.opts, stacked = f.opts;
    columns["bilingualLayout"] = "columns";
    stacked["bilingualLayout"] = "stacked";
    int count = 0;
    const auto a = page(input, columns, 0, 0, &count);
    const auto b = page(input, stacked, 0, 0, &count);
    assert(a != b && dark(a) > 100 && dark(b) > 100);
}

#if DOCUCRAFT_HAS_COMIC
std::vector<uint8_t> picture(int w, int h, int shade) {
    Bitmap8 bm{w, h, std::vector<uint8_t>((size_t)w * h, 255)};
    for (int y = h / 4; y < h * 3 / 4; ++y)
        for (int x = w / 8; x < w * 7 / 8; ++x) bm.pixels[(size_t)y * w + x] = (uint8_t)(shade + x % 40);
    std::vector<uint8_t> jpeg;
    assert(encodeJpegGray(bm, 85, &jpeg));
    return jpeg;
}

fs::path comicArchive(const Fixture& f, const char* name, std::vector<std::pair<int, int>> sizes) {
    const fs::path path = f.dir / name;
    ZipWriter zip;
    assert(zip.open(path));
    for (size_t i = 0; i < sizes.size(); ++i) {
        char entry[16];
        std::snprintf(entry, sizeof(entry), "%04zu.jpg", i + 1);
        const auto jpeg = picture(sizes[i].first, sizes[i].second, 20 + 30 * (int)i);
        assert(zip.addEntry(entry, jpeg.data(), jpeg.size()));
    }
    assert(zip.close());
    return path;
}

void comicPreviewDiagnostics() {
    Fixture f;
    auto path = f.dir / "private-book.cbz";
    ZipWriter zip;
    assert(zip.open(path));
    auto jpeg = picture(300, 400, 20);
    assert(zip.addEntry("1-private.jpg", jpeg.data(), jpeg.size()));
    Bitmap8 blank{300, 400, std::vector<uint8_t>(300 * 400, 255)};
    assert(encodeJpegGray(blank, 85, &jpeg));
    assert(zip.addEntry("2-private.jpg", jpeg.data(), jpeg.size()));
    const uint8_t broken[] = {0xff, 0xd8, 0xff, 0x00};
    assert(zip.addEntry("3-private.jpg", broken, sizeof(broken)));
    assert(zip.close());
    f.opts["comicSkipBlank"] = true;
    static std::string events;
    events.clear();
    auto trace = [](const char* job, const char* message) {
        assert(std::strcmp(job, "preview-job") == 0);
        events += message;
        events += "\n";
    };
    Pixels pixels(W * H);
    int count = 0;
    auto draw = [&](int unit) {
        return previewPage(path.u8string().c_str(), f.opts.dump().c_str(), "preview-job",
                           unit, 0, W, H, pixels.data(), W, &count, trace);
    };
    assert(draw(0) == INK_OK && count == 1);
    assert(draw(0) == INK_OK && count == 1);
    assert(draw(1) == INK_OK && count == 0);
    assert(draw(2) == INK_ERR_RENDER);
    assert(events.find("cache=parse hit=1") != std::string::npos);
    assert(events.find("cache=comic hit=1") != std::string::npos);
    assert(events.find("size=300x400") != std::string::npos);
    assert(events.find("comic.blank unit=2") != std::string::npos);
    assert(events.find("comic.decode unit=3 ok=0") != std::string::npos);
    assert(events.find("private") == std::string::npos);
}

void comicImageUnits() {
    Fixture f;
    auto opts = f.opts;
    opts["comicMode"] = true;
    const auto pdf = f.pdf();
    static std::string events;
    events.clear();
    char* jsonText = nullptr;
    assert(previewOutline(pdf.u8string().c_str(), opts.dump().c_str(), "comic-index", &jsonText,
                          [](const char*, const char* line) { events += line; }) == INK_OK);
    const auto images = json::parse(jsonText).at("units");
    ink_free(jsonText);
    assert(events.find("comic.index bytes=0") != std::string::npos);
    int sheets = 0;
    assert(dark(page(pdf, opts, 2, 0, &sheets)) > 100 && sheets == 1);
    auto merged = opts;
    merged["comicSpread"] = 2;
    assert(page(pdf, merged, 1, 0, &sheets) == page(pdf, merged, 2, 0, &sheets));
    assert(images.size() >= 3);
    assert(images.at(0).at("sourcePage") == 0 && images.at(2).at("sourcePage") == 2);
    const auto cbz = comicArchive(f, "pages.cbz", {{300, 400}, {300, 400}, {600, 400}});
    const auto j = outline(cbz, f.opts);
    assert(j.at("kind") == "pages" && j.at("units").size() == 3);
    int count = 0;
    page(cbz, f.opts, 2, 0, &count);
    assert(count == 1);
    auto split = f.opts;
    split["comicSplitSpread"] = 1;
    const auto right = page(cbz, split, 2, 0, &count);
    assert(count == 2);
    const auto left = page(cbz, split, 2, 1, &count);
    assert(count == 2 && right != left);

    const auto spreads = comicArchive(f, "spreads.cbz", {{300, 400}, {300, 400}, {300, 400}});
    auto joined = f.opts;
    joined["comicSpread"] = 2;
    const auto one = page(spreads, joined, 1, 0, &count);
    assert(count == 1);
    const auto two = page(spreads, joined, 2, 0, &count);
    assert(count == 1 && one == two && one != page(spreads, joined, 0, 0, &count));
}

fs::path textOnlyPdf(const fs::path& path) {
    fz_context* ctx = fz_new_context(nullptr, nullptr, 0);
    assert(ctx);
    pdf_document* doc = pdf_create_document(ctx);
    fz_rect box = fz_make_rect(0, 0, 300, 400);
    pdf_obj* res = pdf_new_dict(ctx, doc, 0);
    const char* draw = "0 0 300 400 re S\n";
    fz_buffer* contents = fz_new_buffer_from_copied_data(
        ctx, reinterpret_cast<const unsigned char*>(draw), std::strlen(draw));
    pdf_obj* pageObj = pdf_add_page(ctx, doc, box, 0, res, contents);
    pdf_insert_page(ctx, doc, -1, pageObj);
    pdf_save_document(ctx, doc, path.u8string().c_str(), nullptr);
    fz_drop_buffer(ctx, contents);
    pdf_drop_obj(ctx, res);
    pdf_drop_obj(ctx, pageObj);
    pdf_drop_document(ctx, doc);
    fz_drop_context(ctx);
    return path;
}

void comicOutlineReportsEmptyForImagelessSources() {
    Fixture f;
    auto opts = f.opts;
    opts["comicMode"] = true;

    const fs::path blank = textOnlyPdf(f.dir / "text-only.pdf");
    const auto j = outline(blank, opts);
    assert(j.at("kind") == "pages" && j.at("units").empty());

    const fs::path out = f.dir / "out.cbz";
    assert(ink_convert(blank.u8string().c_str(), out.u8string().c_str(), opts.dump().c_str(),
                       "empty-comic-pdf", nullptr, nullptr, nullptr, nullptr) == INK_ERR_PARSE);

    const fs::path corrupt = f.write("corrupt.pdf", "not a pdf");
    char* outJson = nullptr;
    assert(ink_preview_outline(corrupt.u8string().c_str(), opts.dump().c_str(), "corrupt",
                               &outJson) == INK_ERR_PARSE);
    assert(outJson == nullptr);
}
#endif

#if DOCUCRAFT_TEST_EPUB
fs::path writeEpub(const fs::path& epub, const std::vector<std::pair<std::string, std::string>>& files) {
    ZipWriter zip;
    assert(zip.open(epub));
    auto add = [&](const std::string& path, const std::string& text) {
        assert(zip.addEntry(path.c_str(), reinterpret_cast<const uint8_t*>(text.data()), text.size()));
    };
    add("mimetype", "application/epub+zip");
    add("META-INF/container.xml",
        R"(<container><rootfiles><rootfile full-path="main.opf"/></rootfiles></container>)");
    std::string manifest, spine;
    for (size_t i = 0; i < files.size(); ++i) {
        const std::string id = "c" + std::to_string(i);
        if (files[i].first == "nav.xhtml") {
            manifest += R"(<item id="nav" properties="nav" href="nav.xhtml" media-type="application/xhtml+xml"/>)";
            continue;
        }
        if (files[i].first == "toc.ncx") {
            manifest += R"(<item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>)";
            continue;
        }
        if (files[i].first == "photo.jpg") {
            manifest += R"(<item id="photo" href="photo.jpg" media-type="image/jpeg"/>)";
            continue;
        }
        if (files[i].first == "preface.css") {
            manifest += R"(<item id="css" href="preface.css" media-type="text/css"/>)";
            continue;
        }
        manifest += "<item id=\"" + id + "\" href=\"" + files[i].first +
                    "\" media-type=\"application/xhtml+xml\"/>";
        spine += "<itemref idref=\"" + id + "\"/>";
    }
    add("main.opf", "<package><manifest>" + manifest + "</manifest><spine toc=\"ncx\">" + spine + "</spine></package>");
    for (const auto& [path, text] : files) add(path, text);
    assert(zip.close());
    return epub;
}

std::string paragraphs(const std::string& line, int n) {
    std::string out;
    for (int i = 0; i < n; ++i) out += "<p>" + line + std::to_string(i) + ".</p>";
    return out;
}

void bilingualEpubIndexAndChapter() {
    Fixture f;
    auto extract = [&](const fs::path& path, json opts) {
        auto dir = f.dir / "out";
        fs::remove_all(dir);
        assert(ink_extract(path.u8string().c_str(), opts.dump().c_str(), dir.u8string().c_str(),
                           "chapter", nullptr, nullptr, nullptr, nullptr) == INK_OK);
        return json::parse(std::ifstream(dir / "source.json"));
    };
    const auto path = writeEpub(f.dir / "chapters.epub", {
        {"nav.xhtml", R"(<html><body><nav epub:type="toc"><ol>
            <li><a href="one.xhtml">First</a><ol><li><a href="one.xhtml#sub">Second</a></li></ol></li>
            <li><a href="end.xhtml#last">End</a></li></ol></nav></body></html>)"},
        {"before.xhtml", "<html><body><p>preface</p></body></html>"},
        {"one.xhtml", R"(<html><body><p>before</p><img src="photo.jpg"/><h2 id="sub">start</h2></body></html>)"},
        {"mid.xhtml", "<html><body><p>continued</p></body></html>"},
        {"end.xhtml", R"(<html><body><p>tail</p><h1 id="last">after</h1><img src="photo.jpg"/></body></html>)"},
        {"photo.jpg", "photo"}
    });
    const json index = extract(path, {{"epubIndexOnly", true}});
    assert(index["blocks"].empty());
    assert(index["sections"].size() == 4 && index["sections"][2]["level"] == 2);
    assert(std::distance(fs::directory_iterator(f.dir / "out"), fs::directory_iterator{}) == 1);
    const auto key = index["sections"][2].at("target");
    const auto chapter = extract(path, {{"epubPreviewChapter", key}});
    auto text = chapter["blocks"].dump();
    assert(text.find("start") != std::string::npos && text.find("continued") != std::string::npos);
    assert(text.find("tail") != std::string::npos && text.find("after") == std::string::npos);
    assert(text.find("before") == std::string::npos && text.find("preface") == std::string::npos);
    assert(std::distance(fs::directory_iterator(f.dir / "out"), fs::directory_iterator{}) == 1);
    const auto first = extract(path, {{"epubPreviewChapter", index["sections"][1]["target"]}});
    assert(first["blocks"].dump().find("start") == std::string::npos);
    assert(first["blocks"].dump().find("img_") != std::string::npos);
    const auto full = extract(path, json::object());
    assert(full["sections"][2]["target"] == key);
    assert(full["sections"][1]["lastBlock"] == full["sections"][2]["lastBlock"]);
    auto ncx = writeEpub(f.dir / "old.epub", {
        {"toc.ncx", R"(<ncx><navMap><navPoint><navLabel><text>NCX</text></navLabel>
            <content src="a.xhtml"/></navPoint></navMap></ncx>)"},
        {"a.xhtml", "<html><body><p>body</p></body></html>"}
    });
    auto legacy = extract(ncx, {{"epubIndexOnly", true}});
    assert(legacy["blocks"].empty() && legacy["sections"][0]["title"] == "NCX");
    const auto plain = writeEpub(f.dir / "plain.epub", {{"a.xhtml","<html><body><h1>title</h1></body></html>"}});
    assert(extract(plain, {{"epubIndexOnly", true}})["sections"].empty());
    assert(!extract(plain, json::object())["sections"].empty());
}

void epubStylesStayInTheirChapter() {
    Fixture f;
    const auto epub = writeEpub(f.dir / "styles.epub", {
        {"preface.css", "p { font-style: italic }"},
        {"one.xhtml", R"(<html><head><link rel="stylesheet" href="preface.css"/></head>
                          <body><p>Preface</p></body></html>)"},
        {"two.xhtml", "<html><body><p>Body<i>emphasis</i>after</p></body></html>"}});
    Document doc;
    assert(parseEpub(epub, &doc, nullptr));
    std::vector<std::string> italic;
    for (const auto& block : doc.blocks)
        for (const auto& run : block.runs)
            if (run.kind == InlineKind::Emphasis) italic.push_back(run.text);
    assert((italic == std::vector<std::string>{"Preface", "emphasis"}));
}

void epubPageMarginsComeFromReader() {
    Fixture f;
    auto book = [&](const char* name, const std::string& css) {
        return writeEpub(f.dir / name, {{"chapter.xhtml",
            "<html><head><style>" + css + "</style></head><body><h1>Title</h1>" +
            paragraphs("The tide turns as the fog lifts over the northern bay, line ", 40) +
            "</body></html>"}});
    };
    const auto plain = book("plain.epub", "");
    const auto styled = book("styled.epub", "body { margin: 2em 15em 2em 6em; padding: 1em }");
    for (const char* engine : {"legacy", "mupdf"}) {
        f.opts["epubEngine"] = engine;
        int a = 0, b = 0;
        const auto expected = page(plain, f.opts, 0, 0, &a);
        assert(page(styled, f.opts, 0, 0, &b) == expected && a == b);
        auto wide = f.opts;
        wide["marginLeft"] = 90;
        assert(page(styled, wide, 0, 0, &b) != expected);
    }
}

void epubSpacingAndParseReuse() {
    Fixture f;
    const auto path = writeEpub(f.dir / "reader.kepub.epub", {
        {"preface.css", "body{line-height:130%} p{line-height:1.4em;margin:1.3em 0;font-size:1.13em}"},
        {"one.xhtml", R"(<html><head><link rel="stylesheet" href="preface.css"/></head><body><h1>头发</h1>)" +
            paragraphs("The tide turns as the fog lifts over the northern bay, line ", 48) +
            "</body></html>"}});
    auto base = f.opts;
    base["lineHeightMul"] = 1.35;
    base["paragraphSpacing"] = 0;
    const int before = parses();
    for (const char* engine : {"legacy", "mupdf"}) {
        base["epubEngine"] = engine;
        int count = 0, expanded = 0;
        const auto first = page(path, base, 0, 0, &count);
        auto line = base, para = base;
        line["lineHeightMul"] = 2.2;
        para["paragraphSpacing"] = 30;
        assert(page(path, line, 0, 0, &expanded) != first && expanded > count);
        assert(page(path, para, 0, 0, &expanded) != first && expanded > count);
    }
    base["epubEngine"] = "legacy";
    int count = 0;
    auto first = page(path, base, 0, 0, &count);
    auto dense = base, zh = base, footer = base;
    dense["preset"] = "web";
    zh["zhConvert"] = "s2t";
    footer["footerProgress"] = true;
    page(path, dense, 0, 0, &count);
    assert(page(path, zh, 0, 0, &count) != first);
    assert(outline(path, zh)["units"][0]["title"] == "頭髮");
    assert(page(path, footer, 0, 0, &count) != first);
    assert(page(path, base, 0, 0, &count) == first);
    assert(parses() == before + 1);
}

void epubOpeningPrecedesFullOutline() {
    Fixture f;
    std::vector<std::pair<std::string, std::string>> chapters;
    for (int i = 0; i < 12; ++i) {
        auto name = "Chapter " + std::to_string(i);
        chapters.emplace_back(std::to_string(i) + ".xhtml",
            "<html><body><h1>" + name + "</h1><p>Opening text.</p></body></html>");
    }
    const auto path = writeEpub(f.dir / "long.epub", chapters);
    auto opening = f.opts;
    opening["previewEpubOpening"] = true;
    const auto early = outline(path, opening);
    assert(early.value("partial", false));
    assert(early.at("units").size() == 8);
    const int before = parses();
    int count = 0;
    assert(dark(page(path, opening, 0, 0, &count)) > 100);
    assert(parses() == before);
    const auto all = outline(path, f.opts);
    assert(!all.value("partial", false) && all.at("units").size() == chapters.size());
    assert(parses() == before + 1);
    assert(dark(page(path, f.opts, 11, 0, &count)) > 100);
    assert(outline(path, opening) == all && parses() == before + 1);
}

void epubPreviewDefersPhotosUntilLayout() {
    Fixture f;
    const auto jpeg = picture(300, 400, 20);
    const auto path = writeEpub(f.dir / "photo.epub", {
        {"chapter.xhtml", R"(<html><body><h1>One</h1><p>Opening</p><h1>Two</h1><img src="photo.jpg"/></body></html>)"},
        {"photo.jpg", std::string(jpeg.begin(), jpeg.end())}});
    Document doc;
    EpubPreview preview;
    assert(parseEpub(path, &doc, nullptr, &preview));
    assert(preview.imagePaths.size() == 1 && preview.imagePaths[0] == "photo.jpg");
    assert(doc.images.size() == 1 && doc.images[0].rawBytes.empty());
    Document full;
    assert(parseEpub(path, &full, nullptr));
    assert(full.images.size() == 1 && full.images[0].rawBytes == jpeg);
    f.opts["epubEngine"] = "legacy";
    assert(outline(path, f.opts).at("units").size() == 2);
    int count = 0;
    const auto opening = page(path, f.opts, 0, 0, &count);
    const auto photo = page(path, f.opts, 1, 0, &count);
    assert(dark(photo) > dark(opening) + 10000);
}

void epubChapterLaysOutSpineDocument() {
    Fixture f;
    const fs::path epub = writeEpub(f.dir / "two.epub", {
        {"one.xhtml", "<html><body><h1>One</h1><p>Short opening.</p></body></html>"},
        {"two.xhtml", "<html><body><h1>Two</h1>" +
                      paragraphs("The tide turns as the fog lifts over the northern bay, line ", 40) +
                      "</body></html>"}});

    const auto units = outline(epub, f.opts).at("units");
    assert(units.size() == 2 && units[0].at("title") == "One" && units[1].at("title") == "Two");
    int first = 0, second = 0;
    page(epub, f.opts, 0, 0, &first);
    const auto mupdf = page(epub, f.opts, 1, 0, &second);
    assert(first == 1 && second >= 2 && dark(mupdf) > 100);
    auto legacy = f.opts;
    legacy["epubEngine"] = "legacy";
    int count = 0;
    assert(page(epub, legacy, 1, 0, &count) != mupdf && count >= 2);
}

void epubUnitsSharingFileDiffer() {
    Fixture f;
    const fs::path epub = writeEpub(f.dir / "shared.epub", {
        {"all.xhtml", "<html><body><h1>First</h1>" + paragraphs("Alpha beta gamma delta, line ", 12) +
                      "<h1>Second</h1>" + paragraphs("Omega psi chi phi upsilon, row ", 30) +
                      "</body></html>"}});
    const auto units = outline(epub, f.opts).at("units");
    assert(units.size() == 2 && units[0].at("title") == "First" && units[1].at("title") == "Second");
    int first = 0, second = 0;
    const auto a = page(epub, f.opts, 0, 0, &first);
    const auto b = page(epub, f.opts, 1, 0, &second);
    assert(first >= 1 && second >= 1 && dark(a) > 100 && dark(b) > 100);
    assert(a != b);
#if DOCUCRAFT_HAS_COMIC
    auto comicOpts = f.opts;
    comicOpts["comicMode"] = true;
    const auto comicOutline = outline(epub, comicOpts);
    assert(comicOutline.at("kind") == "pages" && comicOutline.at("units").empty());
#endif
}
#endif
void previewDrawsEstimatedFooter() {
    Fixture f;
    std::string text = "Part One\n\n";
    for (int i = 0; i < 18; ++i) text += "Alpha beta gamma delta epsilon zeta eta theta. ";
    text += "\n\nPart Two\n\n";
    for (int i = 0; i < 18; ++i) text += "Iota kappa lambda mu nu xi omicron pi rho sigma. ";
    const fs::path path = f.write("footer.txt", text);

    auto noFooter = f.opts;
    noFooter["footerProgress"] = false;
    auto withFooter = f.opts;
    withFooter["footerProgress"] = true;

    int countOff = 0, countOn = 0;
    const auto plain = page(path, noFooter, 0, 0, &countOff);
    const auto drawn = page(path, withFooter, 0, 0, &countOn);
    assert(countOff >= 1 && countOn >= 1 && plain != drawn);

    auto bottomBandHasFooter = [](const Pixels& p) {
        int track = 0, ink = 0;
        for (int y = H - 24; y < H; ++y) {
            for (int x = 0; x < W; ++x) {
                const uint8_t v = p[(size_t)y * W + x];
                if (v == 216) ++track;
                else if (v >= 95 && v <= 165) ++ink;
            }
        }
        return track > 40 && ink > 50;
    };
    assert(!bottomBandHasFooter(plain));
    assert(bottomBandHasFooter(drawn));

    const auto ch2 = page(path, withFooter, 1, 0, &countOn);
    assert(bottomBandHasFooter(ch2));
    auto countFill = [](const Pixels& p) {
        int fill = 0;
        for (int y = H - 24; y < H; ++y)
            for (int x = 0; x < W; ++x)
                if (p[(size_t)y * W + x] == 108) ++fill;
        return fill;
    };
    assert(countFill(ch2) > countFill(drawn));

#if DOCUCRAFT_TEST_EPUB
    const fs::path epub = writeEpub(f.dir / "footer.epub", {
        {"one.xhtml", "<html><body><h1>One</h1>" +
                      paragraphs("The tide turns as the fog lifts over the bay, line ", 18) +
                      "</body></html>"},
        {"two.xhtml", "<html><body><h1>Two</h1>" +
                      paragraphs("Night settles softly along the northern ridge, line ", 18) +
                      "</body></html>"}});
    const auto epubPlain = page(epub, noFooter, 0, 0, &countOff);
    const auto epubDrawn = page(epub, withFooter, 0, 0, &countOn);
    assert(epubPlain != epubDrawn);
    assert(!bottomBandHasFooter(epubPlain));
    assert(bottomBandHasFooter(epubDrawn));
    const auto epubCh2 = page(epub, withFooter, 1, 0, &countOn);
    assert(countFill(epubCh2) > countFill(epubDrawn));
#endif
}

}

int main() {
    writeFont();
    markdownHeadingsFlowAcrossPreviewPages();
    textSectionsReportOwnChars();
    pdfReportsSourcePages();
    formalSessionSurvivesPreview();
    releaseIsIdempotent();
    markdownPagesRenderInk();
    outOfRangePageKeepsCount();
    layoutChangeReusesParse();
    replacedFileInvalidatesCache();
    cancelledRequestStoresNothing();
    ocrPlanReadsFormalThenComputesPreview();
    textlessPdfPageReportsZero();
    rasterUnitsDiffer();
    rasterSpreadPreviewsSheets();
    reflowSpreadPreviewsSheets();
    notePreviewWindow();
    noteRegionsAndSpreadExport();
    bilingualJsonLayoutsDiffer();
#if DOCUCRAFT_HAS_COMIC
    comicPreviewDiagnostics();
    comicImageUnits();
    comicOutlineReportsEmptyForImagelessSources();
#endif
#if DOCUCRAFT_TEST_EPUB
    bilingualEpubIndexAndChapter();
    epubStylesStayInTheirChapter();
    epubPageMarginsComeFromReader();
    epubSpacingAndParseReuse();
    epubOpeningPrecedesFullOutline();
    epubPreviewDefersPhotosUntilLayout();
    epubChapterLaysOutSpineDocument();
    epubUnitsSharingFileDiffer();
#endif
    previewDrawsEstimatedFooter();
    ink_preview_release();
    fs::remove_all(gFontDir);
}
