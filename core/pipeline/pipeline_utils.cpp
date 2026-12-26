#include "pipeline/pipeline_utils.h"
#include "encode/flate.h"
#include "encode/jpeg.h"
#include "docucraft/presets.h"
#include "image/image_decoder.h"

#include <chrono>
#include <cstring>
#include <fstream>
#include <map>
#include <thread>
#include <time.h>

namespace docucraft {

std::string lowerExt(const std::filesystem::path& p) {
    std::string e = p.extension().u8string();
    for (char& c : e) c = (char)std::tolower((unsigned char)c);
    return e;
}

// "<name>.bilingual.json": paired source/translation blocks for the
// side-by-side layout (parser/bilingual_parser.h).
bool isBilingualJson(const std::filesystem::path& p) {
    std::string n = p.filename().u8string();
    for (char& c : n) c = (char)std::tolower((unsigned char)c);
    static const std::string kSuffix = ".bilingual.json";
    return n.size() > kSuffix.size()
        && n.compare(n.size() - kSuffix.size(), kSuffix.size(), kSuffix) == 0;
}

void emit(ink_progress_cb cb, void* ud, const char* job, ink_stage_t s, int pct) {
    if (cb) cb(job, (int)s, pct, ud);
}

int renderWorkers(const Options& opts, int pageCount) {
    const int hardwareThreads = std::max(1, (int)std::thread::hardware_concurrency());
#ifdef __ANDROID__
    constexpr int autoLimit = 4;  // Keep the device's existing CPU and memory budget.
#else
    constexpr int autoLimit = 8;
#endif
    const int requested = opts.threadCount > 0
                        ? opts.threadCount
                        : std::min(autoLimit, hardwareThreads);
    return std::min(std::max(1, requested), std::max(1, pageCount));
}

#if DOCUCRAFT_HAS_TEXT_MODE
int pdfSheetWidth(const Options& o) {
    return o.splitLandscape ? o.pageWidth + o.spreadOffset() : o.pageWidth;
}

int outlinePageIndex(const Options& o, int leafIndex0, int pageCount) {
    const int idx = outputPageIndex0(leafIndex0, pageCount, o.reversePages);
    return o.splitLandscape ? idx / 2 : idx;
}

std::vector<HeadingAnchor> epubOutlineForLayout(const Document& doc,
                                                const LayoutResult& layout) {
    std::vector<HeadingAnchor> result;
    for (const auto& entry : doc.epubToc) {
        if (entry.sourceSpineIndex < 0) continue;
        int page = -1;
        int fragmentPage = -1;
        for (size_t bi = 0; bi < doc.blocks.size()
                          && bi < layout.blockPageIndex.size(); ++bi) {
            const Block& b = doc.blocks[bi];
            if (b.sourceSpineIndex != entry.sourceSpineIndex) continue;
            if (page < 0) page = layout.blockPageIndex[bi];
            if (entry.fragment.empty()) break;
            if (std::find(b.anchorIds.begin(), b.anchorIds.end(), entry.fragment)
                    != b.anchorIds.end()) {
                fragmentPage = layout.blockPageIndex[bi];
                break;
            }
        }
        if (fragmentPage >= 0) page = fragmentPage;
        if (page < 0 || page >= (int)layout.pages.size()) continue;
        HeadingAnchor a;
        a.title = entry.title;
        a.level = entry.level;
        a.pageIndex0 = page;
        a.yOnPage = 0.0f;
        result.push_back(std::move(a));
    }
    return result;
}

// Letters and digits of s, ASCII lowercased; used to match a bookmark title
// against the text of the block it points at.
std::string outlineMatchKey(const std::string& s, size_t limit) {
    std::string key;
    for (size_t i = 0; i < s.size() && key.size() < limit;) {
        const unsigned char c = (unsigned char)s[i];
        const size_t len = c < 0x80 ? 1 : (c >> 5) == 0x6 ? 2 : (c >> 4) == 0xE ? 3 : 4;
        if (c < 0x80) {
            if (std::isalnum(c)) key.push_back((char)std::tolower(c));
        } else {
            const bool punct = (c == 0xE2 && i + 1 < s.size() && (unsigned char)s[i + 1] < 0x82)   // U+2000..U+207F
                || (c == 0xE3 && i + 1 < s.size() && (unsigned char)s[i + 1] == 0x80)            // U+3000..U+303F
                || (c == 0xEF && i + 1 < s.size() && (unsigned char)s[i + 1] == 0xBC);           // U+FF00..U+FF3F
            if (!punct) key.append(s, i, len);
        }
        i += len;
    }
    return key;
}

// Imported PDF bookmarks point at source pages. PDF text reflow tags each
// block with its source page (Block::sourceSpineIndex); a bookmark goes to
// the output page of the block on its source page that starts with its
// title, else to the first block of that source page.
std::vector<HeadingAnchor> pdfOutlineForLayout(const Document& doc, const LayoutResult& layout) {
    bool mapped = false;
    for (const auto& b : doc.blocks) mapped |= b.sourceSpineIndex >= 0;
    if (!mapped) return doc.importedOutline;
    std::vector<HeadingAnchor> result;
    const size_t n = std::min(doc.blocks.size(), layout.blockPageIndex.size());
    for (const auto& entry : doc.importedOutline) {
        const std::string title = outlineMatchKey(entry.title, 48);
        int page = -1, fallback = -1;
        for (size_t bi = 0; bi < n; ++bi) {
            const Block& b = doc.blocks[bi];
            if (b.sourceSpineIndex < entry.pageIndex0 || b.kind == BlockKind::PageBreak) continue;
            if (fallback < 0) fallback = layout.blockPageIndex[bi];
            if (b.sourceSpineIndex > entry.pageIndex0) break;
            if (title.empty()) break;
            std::string text;
            for (const auto& r : b.runs) text += r.text;
            const std::string key = outlineMatchKey(text, title.size());
            if (!key.empty() && key.size() >= std::min<size_t>(title.size(), 4) &&
                title.compare(0, key.size(), key) == 0) {
                page = layout.blockPageIndex[bi];
                break;
            }
        }
        if (page < 0) page = fallback;
        if (page < 0 || page >= (int)layout.pages.size()) continue;
        HeadingAnchor a = entry;
        a.pageIndex0 = page;
        a.yOnPage = 0.0f;
        result.push_back(std::move(a));
    }
    return result;
}

std::vector<PdfLink> legacyLinksForPage(const Document& doc,
                                        const LayoutResult& layout,
                                        int pageIndex0, bool vertical) {
    if (pageIndex0 < 0 || pageIndex0 >= (int)layout.pages.size()) return {};
    struct Box { float x0, y0, x1, y1; };
    std::map<std::string, Box> boxes;
    for (const auto& g : layout.pages[(size_t)pageIndex0].glyphs) {
        if (!g.linkTarget || g.sourceUtf8.empty()) continue;
        float x0, y0, x1, y1;
        if (!vertical) {
            x0 = g.x;
            x1 = g.x + std::max(1.0f, g.advance);
            y0 = g.y - std::max(1.0f, g.fontPx * 0.95f);
            y1 = g.y + std::max(1.0f, g.fontPx * 0.18f);
        } else {
            x0 = g.x - std::max(1.0f, g.fontPx * 0.52f);
            x1 = g.x + std::max(1.0f, g.fontPx * 0.52f);
            y0 = g.y - std::max(1.0f, g.fontPx * 0.15f);
            y1 = g.y + std::max(1.0f, g.advance);
        }
        auto it = boxes.find(*g.linkTarget);
        if (it == boxes.end()) boxes.emplace(*g.linkTarget, Box{x0, y0, x1, y1});
        else {
            it->second.x0 = std::min(it->second.x0, x0);
            it->second.y0 = std::min(it->second.y0, y0);
            it->second.x1 = std::max(it->second.x1, x1);
            it->second.y1 = std::max(it->second.y1, y1);
        }
    }
    std::vector<PdfLink> links;
    for (const auto& kv : boxes) {
        std::string target = kv.first;
        const size_t hash = target.find('#');
        const std::string targetPath = hash == std::string::npos
                                     ? target : target.substr(0, hash);
        const std::string fragment = hash == std::string::npos
                                   ? std::string() : target.substr(hash + 1);
        // The block holding the #fragment anchor; the file's first block when
        // there is no fragment or it is not found.
        int targetPage = -1;
        for (size_t bi = 0; bi < doc.blocks.size()
                          && bi < layout.blockPageIndex.size(); ++bi) {
            const Block& b = doc.blocks[bi];
            if (b.sourcePath != targetPath) continue;
            if (targetPage < 0) targetPage = layout.blockPageIndex[bi];
            if (fragment.empty()) break;
            if (std::find(b.anchorIds.begin(), b.anchorIds.end(), fragment)
                    != b.anchorIds.end()) {
                targetPage = layout.blockPageIndex[bi];
                break;
            }
        }
        PdfLink link;
        link.x0 = kv.second.x0;
        link.y0 = kv.second.y0;
        link.x1 = kv.second.x1;
        link.y1 = kv.second.y1;
        if (targetPage >= 0) link.targetPage0 = targetPage;
        else link.uri = target;
        links.push_back(std::move(link));
    }
    return links;
}

int rightLeafShiftPx(const Options& o, int outLeafIdx0) {
    if (!o.splitLandscape || (outLeafIdx0 % 2) == 0) return 0;
    return std::max(0, o.marginLeft - o.marginRight);
}

void shiftGlyphsAndLinksLeft(std::vector<PlacedGlyph>* glyphs,
                             std::vector<PdfLink>* links, int dx) {
    if (dx <= 0) return;
    if (glyphs) {
        for (auto& g : *glyphs) {
            g.x -= (float)dx;
            if (g.hasTextOrigin) g.textX -= (float)dx;
        }
    }
    if (links) {
        for (auto& l : *links) {
            l.x0 -= (float)dx;
            l.x1 -= (float)dx;
        }
    }
}

void applyBookSpread(Options* o, Logger* log) {
    if (!o || !o->splitLandscape) return;
    // Each leaf is a whole portrait page; the sheet is two of them side by
    // side (2*portW x portH). A reader in landscape fits the sheet height to
    // the screen and scrolls across.
    const int portW = std::min(o->pageWidth, o->pageHeight);
    const int portH = std::max(o->pageWidth, o->pageHeight);
    o->pageWidth = std::max(1, portW);
    o->pageHeight = std::max(1, portH);
    auto spreadInnerMargin = [](int outer, int leafW) -> int {
        const int raw = (int)std::lround(outer * 0.28);
        const int maxInner = std::max(16, leafW / 12);
        return std::min(outer, std::clamp(raw, 16, maxInner));
    };
    if (o->preset == "note") {
        if (const ReadingPreset* p = findReadingPreset("note")) {
            const ResolvedPresetMargins margins =
                resolveReadingPresetMargins(*p, o->pageWidth, o->pageHeight);
            o->marginLeft = margins.left;
            o->marginRight = spreadInnerMargin(margins.left, o->pageWidth);
            o->marginTop = margins.top;
            o->marginBottom = margins.bottom;
        }
    } else {
        const int minimum = o->pdfMode == PdfMode::Raster ? 0 : 1;
        const int outer = std::clamp(std::max(o->marginLeft, o->marginRight), minimum, std::max(1, o->pageWidth / 3));
        o->marginLeft = outer;
        o->marginRight = spreadInnerMargin(outer, o->pageWidth);
    }
    if (log) {
        char msg[192];
        std::snprintf(msg, sizeof(msg),
            "book spread: leaf=%dx%d sheet=%dx%d margins=L%d,R%d,T%d,B%d gutter=%d",
            o->pageWidth, o->pageHeight, pdfSheetWidth(*o), o->pageHeight,
            o->marginLeft, o->marginRight, o->marginTop, o->marginBottom,
            o->marginRight * 2);
        log->log(LogLevel::Info, "pipeline", msg);
    }
}

Bitmap8 joinSpreadLeaves(const Bitmap8* left, Bitmap8* right, const Options& o,
                         bool raster) {
    Bitmap8 sheet;
    const int rightX = raster && left && right ? o.rasterRightX(left->width, right->width) : o.spreadOffset();
    sheet.width = raster && left ? (right ? rightX + right->width : left->width) : o.pageWidth + rightX;
    sheet.height = o.pageHeight;
    sheet.pixels.assign((size_t)sheet.width * sheet.height, 255);
    auto place = [&](const Bitmap8* leaf, int x) {
        if (!leaf || leaf->width <= 0 || leaf->height <= 0) return;
        Bitmap8 fitted;
        if ((!raster && leaf->width != o.pageWidth) || leaf->height != o.pageHeight) {
            scaleToFit(*leaf, o.pageWidth, o.pageHeight, &fitted);
            leaf = &fitted;
        }
        for (int y = 0; y < leaf->height; ++y)
            std::memcpy(sheet.pixels.data() + (size_t)y * sheet.width + x,
                        leaf->pixels.data() + (size_t)y * leaf->width, (size_t)leaf->width);
    };
    if (right && !raster) shiftBitmapLeftForSpread(*right, rightLeafShiftPx(o, 1), nullptr, o.preset == "note");
    if (o.spreadLeftOnTop) {
        place(right, rightX);
        place(left, 0);
    } else {
        place(left, 0);
        place(right, rightX);
    }
    return sheet;
}

// CPU time of the calling thread. The render timing logs print it next to
// wall time: wall far above cpu means the workers were descheduled (device
// background cgroup, throttling), not that the code was slow.
uint64_t threadCpuMs() {
#if defined(_WIN32)
    return 0;
#else
    timespec ts{};
    if (clock_gettime(CLOCK_THREAD_CPUTIME_ID, &ts) != 0) return 0;
    return (uint64_t)ts.tv_sec * 1000u + (uint64_t)ts.tv_nsec / 1000000u;
#endif
}

// A fixed chunk of ALU work and a fixed memset, timed, plus the cpufreq
// readings where sysfs exposes them. Logged before and after each parallel
// render so a device log shows whether the cores ran at full clock: the
// same code at the same clock gives the same numbers on every run.
std::string cpuProbe() {
    using Clock = std::chrono::steady_clock;
    auto ms = [](Clock::duration d) {
        return std::chrono::duration_cast<std::chrono::microseconds>(d).count() / 1000.0;
    };
    volatile uint32_t iters = 10000000u;
    const auto t0 = Clock::now();
    uint64_t x = 88172645463325252ULL;
    for (uint32_t i = 0, n = iters; i < n; ++i)
        x = x * 6364136223846793005ULL + 1442695040888963407ULL;
    const auto t1 = Clock::now();
    std::vector<uint8_t> mem(16u << 20);
    std::memset(mem.data(), 0, mem.size());          // page the buffer in
    const auto t2 = Clock::now();
    std::memset(mem.data(), (int)(x & 0x7F) | 1, mem.size());
    const auto t3 = Clock::now();
    volatile uint8_t sink = mem[(size_t)(x % mem.size())];
    (void)sink;
    std::string freq;
#if defined(__linux__)
    for (int c = 0; c < 16; ++c) {
        char path[96];
        std::snprintf(path, sizeof(path),
                      "/sys/devices/system/cpu/cpu%d/cpufreq/scaling_cur_freq", c);
        std::ifstream in(path);
        long khz = 0;
        if (!(in >> khz)) break;
        if (!freq.empty()) freq += ",";
        freq += std::to_string(khz / 1000);
    }
#endif
    char buf[256];
    std::snprintf(buf, sizeof(buf), "cpu probe: alu=%.1fms (10M lcg) memset=%.0fMB/s%s%s",
                  ms(t1 - t0), 16.0 / std::max(0.001, ms(t3 - t2) / 1000.0),
                  freq.empty() ? "" : " freq-mhz=", freq.c_str());
    return buf;
}

// Text pages without pictures are stored as 4-bit Flate: the panel shows 16
// grey levels anyway, the stream is about 4x smaller than JPEG q90, encodes
// about 3x faster and inflates faster on the device. Pages with pictures keep
// JPEG so photos are not banded. Falls back to JPEG when Flate is unavailable.
//
// "With pictures" means pictures covering at least this share of the page.
// Books use small images as ornaments (a 52x49 divider glyph in one EPUB
// turned 62 of 296 text pages into 1 MB JPEGs); 16 grey levels are enough
// for those, and the panel shows 16 levels regardless.
constexpr double kJpegImageAreaMin = 0.02;

double imageAreaFraction(const PageGlyphs& page, int pageW, int pageH) {
    if (pageW <= 0 || pageH <= 0) return 0.0;
    double area = 0.0;
    for (const auto& im : page.images) {
        const double x0 = std::clamp((double)im.x, 0.0, (double)pageW);
        const double y0 = std::clamp((double)im.y, 0.0, (double)pageH);
        const double x1 = std::clamp((double)im.x + im.w, 0.0, (double)pageW);
        const double y1 = std::clamp((double)im.y + im.h, 0.0, (double)pageH);
        area += std::max(0.0, x1 - x0) * std::max(0.0, y1 - y0);
    }
    return area / ((double)pageW * pageH);
}

double imageAreaFraction(const std::vector<ImageRect>& rects, int pageW, int pageH) {
    if (pageW <= 0 || pageH <= 0) return 0.0;
    double area = 0.0;
    for (const auto& r : rects) {
        const int x0 = std::clamp(r.x0, 0, pageW), x1 = std::clamp(r.x1, 0, pageW);
        const int y0 = std::clamp(r.y0, 0, pageH), y1 = std::clamp(r.y1, 0, pageH);
        area += (double)std::max(0, x1 - x0) * std::max(0, y1 - y0);
    }
    return area / ((double)pageW * pageH);
}

bool encodePageImage(const Bitmap8& bm, double imageAreaFrac, const Options& o,
                     std::vector<uint8_t>* out,
                     StreamingPdfWriter::ImageCodec* codec) {
    const bool wantFlate = o.pageCodec == PageCodec::Flate
                        || (o.pageCodec == PageCodec::Auto
                            && imageAreaFrac < kJpegImageAreaMin);
    if (wantFlate && encodeFlateGray4(bm, out)) {
        *codec = StreamingPdfWriter::ImageCodec::FlateGray4;
        return true;
    }
    *codec = StreamingPdfWriter::ImageCodec::Jpeg;
    return encodeJpegGray(bm, o.jpegQuality, out);
}

SpreadSink makeSpreadSink(StreamingPdfWriter& pdf, const Options& o) {
    SpreadSink sink{pdf};
    sink.split = o.splitLandscape;
    sink.embedText = o.embedTextLayer;
    sink.leafW = o.pageWidth;
    sink.leafH = o.pageHeight;
    sink.rightX = o.spreadOffset();
    sink.leftOnTop = o.spreadLeftOnTop;
    return sink;
}
#endif

}  // namespace docucraft
