#include "render/document_preview.h"

#include <algorithm>
#include <climits>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <nlohmann/json.hpp>

#include "comic.h"
#include "image/image_decoder.h"
#include "logger.h"
#include "pipeline/pipeline_utils.h"
#include "pipeline/session_cache.h"
#include "render/page_raster.h"
#include "util/cancel.h"
#if DOCUCRAFT_HAS_TEXT_MODE
#include "layout/epub_mupdf.h"
#include "layout/horizontal_layout.h"
#include "layout/vertical_layout.h"
#include "pdf/raster_reflow.h"
#include "pipeline/epub_mupdf_pipeline.h"
#include "pipeline/text_fonts.h"
#include "pipeline/text_pipeline.h"
#include "source_export.h"
#include "parser/text_normalizer.h"
#include "parser/zh_convert.h"
#endif
#if DOCUCRAFT_HAS_COMIC
#include "pipeline/comic_pipeline.h"
#if DOCUCRAFT_HAS_PDFIN
#include "parser/pdf_comic_parser.h"
#endif
#endif
#if DOCUCRAFT_HAS_MOBI
#include "parser/ebook_mobi_parser.h"
#endif
#include "parser/epub_parser.h"
#if DOCUCRAFT_HAS_EPUB
#include "util/zip_reader.h"
#endif

namespace docucraft {

namespace fs = std::filesystem;

#if DOCUCRAFT_HAS_TEXT_MODE
double blockEstimateWeight(const Block& b) {
    double w = 0.0;
    for (const auto& run : b.runs) w += (double)run.text.size();
    for (const auto& row : b.rows)
        for (const auto& cell : row.cells)
            for (const auto& run : cell.runs) w += (double)run.text.size();
    if (b.imageIndex >= 0) w += 600.0;
    if (!b.rows.empty()) w += 120.0 * (double)b.rows.size();
    return std::max(1.0, w);
}

#endif

// One parse of the input file.
struct PreviewParse {
    bool comic = false;
    std::shared_ptr<const ComicDocument> images;   // comic: source images
    std::shared_ptr<const Document> doc;           // flow document or one PDF page
#if DOCUCRAFT_HAS_TEXT_MODE
    // Flow units; firstBlock..lastBlock is the unit's own range, without the
    // sections after it. Markdown, bilingual inputs and individual PDF pages use one unit.
    std::vector<SourceSection> units;
    std::vector<double> footerWeights;  // cumulative at unit boundaries
#endif
    bool textless = false;   // PDF page without text layer or OCR text
    EpubPreview epub;
    bool epubMath = false;   // EPUB with math markup: legacy layout (as in dispatch.cpp)
    std::string pdfIdentity;
    int pdfPage = -1;
    int pdfTotalPages = 0;   // PDF reflow: source document page count for footer estimate
};

// One laid-out unit.
struct PreviewUnit {
    std::mutex use;   // one render at a time (the MuPDF engine is not thread-safe)
#if DOCUCRAFT_HAS_TEXT_MODE
    std::shared_ptr<const Document> source;   // pictures and embedded fonts
    Document doc;                             // unit blocks and any deferred EPUB pictures
    LayoutResult layout;
    int firstPage = 0;
    bool morePages = false;
    LoadedFontBytes fonts;
    std::unique_ptr<MupdfEpubEngine> engine;  // EPUB through MuPDF: the spine document
#endif
    std::vector<Bitmap8> pages;               // PDF page images, comic sheets
};

PreviewCache& PreviewCache::instance() {
    static PreviewCache cache;
    return cache;
}

void PreviewCache::release() {
    ParseList retired;
    std::shared_ptr<PreviewUnit> unit;
    std::lock_guard<std::mutex> guard(mutex_);
    ++generation_;
    retired.swap(parsed_);
    unit.swap(unit_);
    unitKey_.clear();
}

int PreviewCache::parseCount() const {
    return parses_.load();
}

uint64_t PreviewCache::generation() const {
    std::lock_guard<std::mutex> guard(mutex_);
    return generation_;
}

std::shared_ptr<const PreviewParse> PreviewCache::parse(const std::string& key) const {
    std::lock_guard<std::mutex> guard(mutex_);
    for (const auto& entry : parsed_)
        if (entry.first == key) return entry.second;
    return nullptr;
}

void PreviewCache::storeParse(const std::string& key, std::shared_ptr<const PreviewParse> value,
                              uint64_t generation) {
    ++parses_;
    // Released after the lock: freeing a large document takes a while.
    ParseList retired;
    std::shared_ptr<PreviewUnit> oldUnit;
    std::lock_guard<std::mutex> guard(mutex_);
    if (generation != generation_) return;
    retired.swap(parsed_);
    // The second visible PDF page must not evict the first on every edit.
    // Keep two pages on each side of the current pair, loaded on demand.
    if (value->pdfPage >= 0) {
        const int first = (value->pdfPage / 2) * 2 - 2;
        for (auto& entry : retired) {
            const auto& other = *entry.second;
            if (other.pdfIdentity == value->pdfIdentity && other.pdfPage != value->pdfPage &&
                other.pdfPage >= first && other.pdfPage < first + 6)
                parsed_.push_back(std::move(entry));
        }
    }
    parsed_.emplace_back(key, std::move(value));
    // A unit laid out from another parse would keep that document alive.
    if (unitKey_.compare(0, key.size(), key) != 0) {
        oldUnit.swap(unit_);
        unitKey_.clear();
    }
}

std::shared_ptr<PreviewUnit> PreviewCache::unit(const std::string& key) const {
    std::lock_guard<std::mutex> guard(mutex_);
    return unit_ && unitKey_ == key ? unit_ : nullptr;
}

void PreviewCache::storeUnit(const std::string& key, std::shared_ptr<PreviewUnit> value,
                             uint64_t generation) {
    std::shared_ptr<PreviewUnit> oldUnit;
    std::lock_guard<std::mutex> guard(mutex_);
    if (generation != generation_) return;
    oldUnit.swap(unit_);
    unit_ = std::move(value);
    unitKey_ = key;
}

std::vector<PdfOcrRequest> previewOcrPlan(const Options& opts, const std::string& identity, int page) {
    PdfOcrRequest formal;
    formal.compute = false;
    formal.ignoreText = opts.pdfIgnoreText;
    formal.identity = identity;
    formal.cacheDir = pdfOcrCacheDir(opts.ocrCacheDir);
    formal.pages = {page};
    std::vector<PdfOcrRequest> plan{formal};
    if (opts.pdfOcr) {
        PdfOcrRequest preview = formal;
        preview.compute = true;
        // Empty keeps the results in memory; never the conversion cache.
        preview.cacheDir = fs::u8path(opts.previewOcrCacheDir);
        plan.push_back(std::move(preview));
    }
    return plan;
}

namespace {

using nlohmann::json;

// Do not forward arbitrary parser messages: they can contain archive paths or book text.
class PreviewLogger final : public Logger {
public:
    PreviewLogger(const char* job, PreviewTrace trace) : job_(job), trace_(trace) {}
    bool enabled() const { return trace_ != nullptr; }

    void event(const char* fmt, ...) const {
        if (!trace_) return;
        char message[256];
        va_list args;
        va_start(args, fmt);
        std::vsnprintf(message, sizeof(message), fmt, args);
        va_end(args);
        trace_(job_, message);
    }

    void log(LogLevel level, const char* tag, const char* msg) override {
        if (!trace_ || !tag || !msg || std::strcmp(tag, "cbz") != 0) return;
        if (level == LogLevel::Warn) ++unreadable;
        if (std::strcmp(msg, "failed to open archive") == 0) event("archive.open failed");
        if (std::strcmp(msg, "no images found in archive") == 0) event("archive.empty");
    }
    int unreadable = 0;

private:
    const char* job_;
    PreviewTrace trace_;
};

struct Request {
    fs::path input;
    Options opts;
    bool epubOpening = false;
    bool noteWindow = false;
    std::string optionsJson;  // as sent: identical JSON, identical pixels
    const char* jobId = nullptr;
    PreviewLogger* log = nullptr;
    std::string identity;  // file identity (path, mtime, size) + sourceIdentity
};

bool validSize(int width, int height) {
    return width > 0 && height > 0 && width <= 16384 && height <= 16384 &&
           (int64_t)width * height <= 64 * 1024 * 1024;
}

ink_status_t makeRequest(const char* input, const char* optionsJson, const char* jobId,
                         PreviewLogger* log, Request* r) {
    r->optionsJson = optionsJson ? optionsJson : "";
    std::string error;
    if (!parseOptions(r->optionsJson, &r->opts, &error) || !validSize(r->opts.pageWidth, r->opts.pageHeight))
        return INK_ERR_INVALID_OPTIONS;
    r->input = fs::u8path(input);
    if ((lowerExt(r->input) == ".epub" || r->opts.preset == "note") && !r->opts.comicMode && !r->optionsJson.empty()) {
        const auto options = json::parse(r->optionsJson, nullptr, false);
        r->epubOpening = lowerExt(r->input) == ".epub" && options.is_object() && options.value("previewEpubOpening", false);
        r->noteWindow = r->opts.preset == "note" && !r->opts.splitLandscape &&
                        options.is_object() && options.value("previewNoteWindow", false);
    }
    std::error_code ec;
    if (!fs::is_regular_file(r->input, ec)) return INK_ERR_OPEN_INPUT;
    r->jobId = jobId;
    r->log = log;
    r->identity = fileIdentity(r->input) + "|" + r->opts.sourceIdentity;
    return INK_OK;
}

ink_status_t pdfPageCount(const fs::path& input, int* count) {
    fz_context* ctx = fz_new_context(nullptr, nullptr, FZ_STORE_DEFAULT);
    if (!ctx) return INK_ERR_INTERNAL;
    ink_status_t status = INK_ERR_PARSE;
    fz_document* doc = nullptr;
    fz_var(doc);
    fz_var(status);
    fz_try(ctx) {
        fz_register_document_handlers(ctx);
        doc = fz_open_document(ctx, input.u8string().c_str());
        if (fz_needs_password(ctx, doc)) {
            status = INK_ERR_DRM_PROTECTED;
        } else {
            *count = fz_count_pages(ctx, doc);
            status = *count > 0 ? INK_OK : INK_ERR_PARSE;
        }
    } fz_always(ctx) {
        fz_drop_document(ctx, doc);
    } fz_catch(ctx) {
        status = INK_ERR_PARSE;
    }
    fz_drop_context(ctx);
    return status;
}

// Checks `index` against the unit's page count, which is stored either way.
ink_status_t pickPage(int pages, int index, int* count) {
    *count = pages;
    return pages == 0 || (index >= 0 && index < pages) ? INK_OK : INK_ERR_INVALID_OPTIONS;
}

ink_status_t loadParse(const Request& r, const Options& opts, const std::string& key,
                       std::shared_ptr<const PreviewParse>* out, int pdfTotalPages = 0) {
    auto& cache = PreviewCache::instance();
    *out = cache.parse(key);
    if (!*out && r.epubOpening) *out = cache.parse(key + "|opening");
    r.log->event("cache=parse hit=%d", *out != nullptr);
    if (*out) return INK_OK;
    const uint64_t generation = cache.generation();
    auto parsed = std::make_shared<PreviewParse>();
    const std::string ext = lowerExt(r.input);
#if DOCUCRAFT_HAS_COMIC
    bool comic = opts.comicMode || isComicExtension(ext);
    if (!comic && isMobiExtension(ext) && !opts.comicModeExplicit) {
#if DOCUCRAFT_HAS_MOBI && DOCUCRAFT_HAS_TEXT_MODE
        ink_status_t status = INK_OK;
        comic = isMobiComicBook(r.input, &status);
        if (currentJobCancelled()) return INK_ERR_CANCELLED;
        if (status != INK_OK) return status;
#else
        comic = true;
#endif
    }
    if (comic) {
        auto images = std::make_shared<ComicDocument>();
        ink_status_t status;
#if DOCUCRAFT_HAS_PDFIN
        if (ext == ".pdf") {
            status = parsePdfComic(r.input, images.get(), r.log, true, true) ? INK_OK : INK_ERR_PARSE;
            if (r.log->enabled()) {
                size_t bytes = 0;
                for (const auto& image : images->pages) bytes += image.data.size();
                r.log->event("comic.index bytes=%zu", bytes);
            }
        } else
#endif
        {
            status = parseComicInput(r.input, images.get(), r.log, /*allowEmpty=*/true);
        }
        r.log->event("comic.parse status=%d images=%zu unreadable=%d", (int)status,
                     images->pages.size(), r.log->unreadable);
        if (currentJobCancelled()) return INK_ERR_CANCELLED;
        if (status != INK_OK) return status;
        parsed->comic = true;
        parsed->images = std::move(images);
    } else
#endif
    {
#if DOCUCRAFT_HAS_TEXT_MODE
        auto doc = std::make_shared<Document>();
        // PDF: one page (Options::pdfPreviewSourcePage), OCR by previewOcrPlan.
        PdfOcrText ocr;
        std::string ocrKey;
        if (!loadPdfOcrForParse(r.input, opts, r.jobId, nullptr, nullptr, r.log, &ocr, &ocrKey))
            return INK_ERR_CANCELLED;
        parsed->epub.opening = r.epubOpening;
        const ink_status_t status = parseInput(r.input, doc.get(), opts, r.log, &ocr, &parsed->epub);
        if (currentJobCancelled()) return INK_ERR_CANCELLED;
        if (status != INK_OK) return status;
        const int n = (int)doc->blocks.size();
        // Markdown headings mark the outline, not page boundaries. Lay out
        // the full document as in the text conversion pipeline.
        if (ext == ".pdf" || ext == ".md" || ext == ".markdown" || isBilingualJson(r.input)) {
            parsed->units.push_back({ext == ".pdf" ? std::string{} : doc->title, 1, 0, n - 1});
            if (ext == ".pdf") {
                parsed->pdfIdentity = r.identity;
                parsed->pdfPage = opts.pdfPreviewSourcePage;
                parsed->pdfTotalPages = pdfTotalPages;
                parsed->textless = true;
                for (const Block& b : doc->blocks) {
                    std::string text = runsPlainText(b.runs);
                    for (const auto& row : b.rows)
                        for (const auto& cell : row.cells) text += runsPlainText(cell.runs);
                    if (std::any_of(text.begin(), text.end(), [](char c) { return (unsigned char)c > ' '; })) {
                        parsed->textless = false;
                        break;
                    }
                }
            }
        } else {
            int pages = 0;
            for (const Block& b : doc->blocks) pages = std::max(pages, b.sourceSpineIndex + 1);
            const auto sections = buildSourceSections(*doc, pages);
            if (currentJobCancelled()) return INK_ERR_CANCELLED;
            double weight = 0;
            int block = 0;
            for (size_t i = 0; i < sections.size(); ++i) {
                // Estimate once per parse, never walk the book on each page.
                while (block < n && block < sections[i].firstBlock)
                    weight += blockEstimateWeight(doc->blocks[block++]);
                parsed->footerWeights.push_back(weight);
                SourceSection own = sections[i];
                own.lastBlock = (i + 1 < sections.size() ? sections[i + 1].firstBlock : n) - 1;
                parsed->units.push_back(std::move(own));
            }
            while (block < n) weight += blockEstimateWeight(doc->blocks[block++]);
            parsed->footerWeights.push_back(weight);
        }
#if DOCUCRAFT_HAS_EPUB
        if (!parsed->epub.partial && ext == ".epub")
            parsed->epubMath = epubContainsMath(r.input);
#endif
        parsed->doc = std::move(doc);
#else
        return INK_ERR_INVALID_OPTIONS;
#endif
    }
    if (currentJobCancelled()) return INK_ERR_CANCELLED;
    cache.storeParse(parsed->epub.partial ? key + "|opening" : key, parsed, generation);
    *out = std::move(parsed);
    return INK_OK;
}

std::string parseKey(const Request& r, const Options& opts) {
    if (!opts.comicMode && lowerExt(r.input) == ".epub") return r.identity + "|epub-text";
    return r.identity + "|" + parseFingerprint(r.input, opts);
}

#if DOCUCRAFT_HAS_TEXT_MODE
size_t codepoints(const std::string& s) {
    return (size_t)std::count_if(s.begin(), s.end(), [](char c) { return ((unsigned char)c & 0xC0) != 0x80; });
}

// Text of the unit's own blocks.
size_t unitChars(const Document& doc, const SourceSection& unit) {
    size_t chars = 0;
    for (int i = std::max(0, unit.firstBlock); i <= unit.lastBlock && i < (int)doc.blocks.size(); ++i) {
        const Block& b = doc.blocks[(size_t)i];
        chars += codepoints(runsPlainText(b.runs));
        for (const auto& row : b.rows)
            for (const auto& cell : row.cells) chars += codepoints(runsPlainText(cell.runs));
    }
    return chars;
}

// The unit's blocks for layout. Pictures keep their index and size; their
// bytes stay in the parsed document, which the renderer reads.
Document unitDocument(const Document& src, const SourceSection& unit) {
    Document doc;
    doc.title = src.title;
    doc.author = src.author;
    const int first = std::max(0, unit.firstBlock);
    const int end = std::min((int)src.blocks.size(), unit.lastBlock + 1);
    if (first < end) doc.blocks.assign(src.blocks.begin() + first, src.blocks.begin() + end);
    doc.images.reserve(src.images.size());
    for (const ImageData& image : src.images) {
        ImageData copy;
        copy.width = image.width;
        copy.height = image.height;
        copy.altText = image.altText;
        copy.formula = image.formula;
        copy.formulaText = image.formulaText;
        doc.images.push_back(std::move(copy));
    }
    doc.hasCssPageMargin = src.hasCssPageMargin;
    std::copy(std::begin(src.cssPageMarginEm), std::end(src.cssPageMarginEm), doc.cssPageMarginEm);
    return doc;
}

// The conversion's fonts for one unit. Embedded font bytes stay in the parsed
// document. log: null after the first open of a unit, to warn once.
bool openPreviewFonts(const LoadedFontBytes& bytes, const std::shared_ptr<const Document>& doc,
                      Logger* log, TextFonts* out) {
    std::vector<FontBytes> embedded;
    embedded.reserve(doc->embeddedFonts.size());
    for (const auto& font : doc->embeddedFonts)
        embedded.push_back(font.bytes.empty() ? FontBytes{} : FontBytes(doc, &font.bytes));
    return openTextFonts(bytes, *doc, embedded, log, out);
}

// The spine document the unit is, or "" when the unit shares its file with
// another unit or spans several: MuPDF lays out whole files only.
std::string wholeSpineDocument(const Document& doc, const SourceSection& unit) {
    const int first = unit.firstBlock, last = unit.lastBlock, n = (int)doc.blocks.size();
    if (first < 0 || last < first || last >= n) return {};
    const std::string& path = doc.blocks[(size_t)first].sourcePath;
    if (path.empty()) return {};
    if (first > 0 && doc.blocks[(size_t)first - 1].sourcePath == path) return {};
    if (last + 1 < n && doc.blocks[(size_t)last + 1].sourcePath == path) return {};
    for (int i = first + 1; i <= last; ++i)
        if (doc.blocks[(size_t)i].sourcePath != path) return {};
    return path;
}

bool usesMupdf(const Request& r, const Options& eff, const PreviewParse& parsed) {
    return lowerExt(r.input) == ".epub" && eff.epubEngine != EpubEngine::Legacy &&
           eff.orientation == Orientation::HorizontalLtr && eff.zhConvert == ZhConvert::None &&
           !(eff.epubEngine == EpubEngine::Auto && parsed.epubMath);
}

struct FooterEstimate {
    int page = 0;
    int total = 0;
};

// Estimates the book-level (page, total) for a previewed slice so turning on
// footerProgress immediately previews the progress bar and page numbers.
FooterEstimate estimatePreviewFooter(const PreviewParse& parsed, int unitIndex,
                                     int pageIndex, int unitPages,
                                     int pdfSourcePage = -1, int pdfTotalPages = 0) {
    const int safeUnitPages = std::max(1, unitPages);
    const int safePageInUnit = std::clamp(pageIndex, 0, safeUnitPages - 1);
    if (pdfTotalPages > 0 && pdfSourcePage >= 0) {
        const int total = std::clamp(pdfTotalPages * safeUnitPages, safeUnitPages, 99999);
        const int page = std::clamp(pdfSourcePage * safeUnitPages + safePageInUnit + 1, 1, total);
        return {page, total};
    }
    const int totalUnits = (int)parsed.units.size();
    if (totalUnits <= 1 || !parsed.doc) {
        return {safePageInUnit + 1, safeUnitPages};
    }
    const auto& weights = parsed.footerWeights;
    const double beforeW = weights[unitIndex];
    const double unitW = weights[unitIndex + 1] - beforeW;
    const double afterW = weights.back() - weights[unitIndex + 1];
    if (unitW >= 400.0) {
        const double pagesPerWeight = (double)safeUnitPages / unitW;
        const int estBefore = (int)std::lround(beforeW * pagesPerWeight);
        const int estAfter = (int)std::lround(afterW * pagesPerWeight);
        const int total = std::clamp(estBefore + safeUnitPages + estAfter, safeUnitPages, 99999);
        const int page = std::clamp(estBefore + safePageInUnit + 1, 1, total);
        return {page, total};
    }
    const int total = std::clamp(totalUnits * safeUnitPages, safeUnitPages, 99999);
    const int page = std::clamp(unitIndex * safeUnitPages + safePageInUnit + 1, 1, total);
    return {page, total};
}

// The spine document holding the unit's first block, laid out by MuPDF as in
// the conversion. INK_ERR_PARSE: MuPDF cannot open it, use the legacy layout.
ink_status_t mupdfUnit(const Request& r, const Options& eff, const std::string& key,
                       const PreviewParse& parsed, int unitIndex,
                       const std::string& spinePath, int pageIndex, Bitmap8* out, int* count) {
    auto& cache = PreviewCache::instance();
    auto unit = cache.unit(key);
    r.log->event("cache=epub hit=%d", unit != nullptr);
    if (!unit) {
        const uint64_t generation = cache.generation();
        auto fresh = std::make_shared<PreviewUnit>();
        fresh->engine = std::make_unique<MupdfEpubEngine>();
        const bool opened = fresh->engine->open(r.input, eff, r.log, spinePath);
        fresh->engine->setLogger(nullptr);   // the logger belongs to this call
        if (currentJobCancelled()) return INK_ERR_CANCELLED;
        if (!opened) return INK_ERR_PARSE;
        cache.storeUnit(key, fresh, generation);
        unit = std::move(fresh);
    }
    std::lock_guard<std::mutex> use(unit->use);
    MupdfEpubEngine& engine = *unit->engine;
    const ink_status_t picked = pickPage(engine.pageCount(), pageIndex, count);
    if (picked != INK_OK || *count == 0) return picked;
    struct Scoped {
        MupdfEpubEngine& engine;
        ~Scoped() { engine.setLogger(nullptr); }
    } scoped{engine};
    engine.setLogger(r.log);
    std::vector<ImageRect> pictures;
    if (!engine.renderPage(pageIndex, out, &pictures)) return INK_ERR_RENDER;
    if (eff.drawRuling) {
        std::vector<PlacedGlyph> glyphs;
        engine.textLayer(pageIndex, &glyphs);
        drawMupdfRuling(out, glyphs, eff);
    }
    uint8_t textLut[256], imageLut[256];
    buildContrastLut(eff.contrastBoost, textLut);
    buildImageContrastLut(eff.imageContrastBoost, imageLut);

    FooterStrip fLeft, fRight;
    FooterEstimate est;
    bool hasFooter = false;
    if (eff.footerProgress) {
        FontFace footerRegular, footerFallback;
        const bool regOk = !eff.fontData.empty()
            ? footerRegular.openFromMemory(eff.fontData.data(), eff.fontData.size())
            : (!eff.fontPath.empty() && footerRegular.open(eff.fontPath));
        const bool fbOk = !eff.fontDataFallback.empty()
            ? footerFallback.openFromMemory(eff.fontDataFallback.data(),
                                            eff.fontDataFallback.size())
            : (!eff.fontPathFallback.empty() && footerFallback.open(eff.fontPathFallback));
        FontFace* footerReg = regOk ? &footerRegular : nullptr;
        FontFace* footerFb = fbOk ? &footerFallback : nullptr;
        if (footerReg) {
            est = estimatePreviewFooter(parsed, unitIndex, pageIndex, *count);
            std::string left, right;
            formatFooterLabels(est.page, est.total, &left, &right);
            const double fp = footerFontPx(eff);
            fLeft = renderFooterStrip(left, fp, false, footerReg, footerFb, false);
            fRight = renderFooterStrip(right, fp, false, footerReg, footerFb, true);
            hasFooter = true;
        }
    }
    finishMupdfPage(out, pictures, eff, textLut, imageLut, engine.pageBackground(),
                    hasFooter ? &fLeft : nullptr,
                    hasFooter ? &fRight : nullptr,
                    est.page, est.total);
    return INK_OK;
}

// A flow unit (or one PDF page in text reflow): the conversion's options
// and layout, the unit's blocks only.
ink_status_t flowUnit(const Request& r, const Options& base, const std::string& key,
                      const std::shared_ptr<const PreviewParse>& parsed, int unitIndex,
                      int pageIndex, Bitmap8* out, int* count,
                      int pdfSourcePage = -1, int pdfTotalPages = 0) {
    if (unitIndex < 0 || unitIndex >= (int)parsed->units.size()) return INK_ERR_INVALID_OPTIONS;
    if (parsed->textless) return pickPage(0, pageIndex, count);
    Options eff = base;
    if (isBilingualJson(r.input)) eff.bilingual = true;
    prepareTextOptions(eff, r.log);
    if (eff.fontSize <= 0 || eff.fontSize > std::max(eff.pageWidth, eff.pageHeight) ||
        eff.lineHeightMul <= 0 || eff.marginLeft >= eff.pageWidth - eff.marginRight ||
        eff.marginTop >= eff.pageHeight - eff.marginBottom)
        return INK_ERR_INVALID_OPTIONS;
    const SourceSection& section = parsed->units[(size_t)unitIndex];
    const Document& doc = *parsed->doc;
    if (!parsed->epub.partial && usesMupdf(r, eff, *parsed)) {
        const std::string spine = wholeSpineDocument(doc, section);
        if (!spine.empty()) {
            const ink_status_t status = mupdfUnit(r, eff, key + "|mupdf|" + spine + "|" +
                                                  layoutFingerprint(eff), *parsed, unitIndex,
                                                  spine, pageIndex, out, count);
            if (status != INK_ERR_PARSE || currentJobCancelled()) return status;
            r.log->log(LogLevel::Warn, "preview", "mupdf epub engine failed; using the legacy layout");
        }
    }
    if (eff.fontPath.empty() && eff.fontData.empty()) return INK_ERR_INVALID_OPTIONS;
    applyCssPageMargins(doc, &eff);

    auto& cache = PreviewCache::instance();
    const std::string unitKey = key + "|layout|" + std::to_string(unitIndex) + "|" +
                                std::to_string((int)eff.zhConvert) + "|" + layoutFingerprint(eff);
    auto unit = cache.unit(unitKey);
    const bool window = r.noteWindow && pageIndex >= 0 && pageIndex < INT_MAX - 6;
    if (unit && (pageIndex < unit->firstPage ||
                 (unit->morePages && (!window || pageIndex >= (int)unit->layout.pages.size()))))
        unit.reset();
    r.log->event("cache=layout hit=%d", unit != nullptr);
    if (!unit) {
        const uint64_t generation = cache.generation();
        auto fresh = std::make_shared<PreviewUnit>();
        fresh->source = parsed->doc;
        const bool whole = lowerExt(r.input) != ".epub" && section.firstBlock == 0 &&
                           section.lastBlock + 1 == (int)doc.blocks.size();
        if (!whole) fresh->doc = unitDocument(doc, section);
        const auto& content = whole ? doc : fresh->doc;
        if (lowerExt(r.input) == ".epub") {
            if (eff.preset == "web") normalizeCompactText(&fresh->doc);
            convertDocumentZh(&fresh->doc, eff.zhConvert);
        }
#if DOCUCRAFT_HAS_EPUB
        // MuPDF reads its own resources. Only the legacy layout needs the
        // dimensions and bytes of the pictures in this particular section.
        if (!parsed->epub.imagePaths.empty()) {
            ZipReader zip;
            bool opened = false;
            for (const auto& block : fresh->doc.blocks) {
                if (currentJobCancelled()) return INK_ERR_CANCELLED;
                if (block.kind != BlockKind::Image || block.imageIndex < 0) continue;
                const auto i = (size_t)block.imageIndex;
                if (i >= parsed->epub.imagePaths.size() || i >= fresh->doc.images.size()) continue;
                if (!opened) {
                    if (!zip.open(r.input)) return INK_ERR_PARSE;
                    zip.entries();
                    opened = true;
                }
                auto& image = fresh->doc.images[i];
                if (zip.read(parsed->epub.imagePaths[i], &image.rawBytes))
                    imageInfo(image.rawBytes.data(), image.rawBytes.size(), &image.width, &image.height);
            }
        }
#endif
        fresh->fonts = loadFontBytes(eff, r.log);
        TextFonts fonts;
        if (!openPreviewFonts(fresh->fonts, fresh->source, r.log, &fonts)) return INK_ERR_RENDER;
#if DOCUCRAFT_HAS_VERTICAL_LAYOUT
        if (eff.orientation == Orientation::VerticalRtl)
            fresh->layout = VerticalLayout(eff, fonts.set, r.log).run(content);
        else
#endif
        {
            HorizontalLayout layout(eff, fonts.set, r.log);
            if (window) {
                fresh->firstPage = std::max(0, pageIndex - 2);
                fresh->layout = layout.runPreview(content, fresh->firstPage, fresh->firstPage + 6, &fresh->morePages);
                r.log->event("note.window first=%d end=%d more=%d", fresh->firstPage,
                              (int)fresh->layout.pages.size(), fresh->morePages);
            } else {
                fresh->layout = layout.run(content);
            }
        }
        // Layout stops early on cancel; a partial result is not kept.
        if (currentJobCancelled()) return INK_ERR_CANCELLED;
        cache.storeUnit(unitKey, fresh, generation);
        unit = std::move(fresh);
    }
    std::lock_guard<std::mutex> use(unit->use);
    const ink_status_t picked = pickPage((int)unit->layout.pages.size(), pageIndex, count);
    if (picked != INK_OK || *count == 0) return picked;
    TextFonts fonts;
    if (!openPreviewFonts(unit->fonts, unit->source, nullptr, &fonts)) return INK_ERR_RENDER;
    PageRaster raster(eff, fonts.set, r.log);
    FooterEstimate est;
    if (eff.footerProgress) {
        est = estimatePreviewFooter(*parsed, unitIndex, pageIndex, *count,
                                    pdfSourcePage, pdfTotalPages);
    }
    // Android's opt-in window hides the denominator until the end is known.
    if (unit->morePages) *count = INT_MAX;
    const auto& pictures = parsed->epub.imagePaths.empty() ? unit->source->images : unit->doc.images;
    return raster.render(unit->layout.pages[(size_t)pageIndex], out, &pictures,
                         est.total, 0, est.page)
               ? INK_OK : INK_ERR_RENDER;
}

// One source page of a PDF in text reflow, OCR as in previewOcrPlan.
ink_status_t pdfTextUnit(const Request& r, int unit, int pageIndex, Bitmap8* out, int* count) {
    Options opts = r.opts;
    opts.pdfMode = PdfMode::Reflow;
    opts.pdfPreviewSourcePage = unit;
    // OCR results depend on cache contents; the parse key only on asking for OCR.
    const std::string key = parseKey(r, opts) + (opts.pdfOcr ? "|ocr" : "");
    std::shared_ptr<const PreviewParse> parsed = PreviewCache::instance().parse(key);
    int totalPages = parsed ? parsed->pdfTotalPages : 0;
    if (parsed) r.log->event("cache=parse hit=1");
    if (!parsed) {
        const ink_status_t status = pdfPageCount(r.input, &totalPages);
        if (status != INK_OK) return status;
        if (unit < 0 || unit >= totalPages) return INK_ERR_INVALID_OPTIONS;
        const ink_status_t loaded = loadParse(r, opts, key, &parsed, totalPages);
        if (loaded != INK_OK) return loaded;
    }
    return flowUnit(r, opts, key, parsed, 0, pageIndex, out, count, unit, totalPages);
}

// One source page of a PDF in page-image mode (runPdfRasterReflow).
ink_status_t pdfRasterUnit(const Request& r, int unit, int pageIndex, Bitmap8* out, int* count) {
    auto& cache = PreviewCache::instance();
    const std::string key = r.identity + "|raster|" + std::to_string(unit) + "|" + r.optionsJson;
    auto cached = cache.unit(key);
    r.log->event("cache=raster hit=%d", cached != nullptr);
    if (!cached) {
        int pages = 0;
        const ink_status_t status = pdfPageCount(r.input, &pages);
        if (status != INK_OK) return status;
        if (unit < 0 || unit >= pages) return INK_ERR_INVALID_OPTIONS;
        const uint64_t generation = cache.generation();
        Options opts = r.opts;
        opts.pdfPreviewSourcePage = unit;
        opts.pdfMaxOutputPages = 0;
        opts.pageImageDir.clear();
        prepareTextOptions(opts, r.log);   // as dispatch.cpp does before the raster path
        auto fresh = std::make_shared<PreviewUnit>();
        const ink_status_t rendered = renderPdfRasterPages(r.input, opts, r.jobId, r.log, &fresh->pages);
        if (currentJobCancelled()) return INK_ERR_CANCELLED;
        if (rendered != INK_OK) return rendered;
        cache.storeUnit(key, fresh, generation);
        cached = std::move(fresh);
    }
    const ink_status_t picked = pickPage((int)cached->pages.size(), pageIndex, count);
    if (picked != INK_OK || *count == 0) return picked;
    *out = cached->pages[(size_t)pageIndex];
    return INK_OK;
}
#endif

#if DOCUCRAFT_HAS_COMIC && DOCUCRAFT_HAS_DITHER
// The source image that shares a sheet with `unit` when pages are joined
// (Options::comicSpread), or -1. Follows ComicSheets: the cover and pages
// wider than tall stay alone, the others pair up in order. Blank pages
// count as pages here.
int spreadPartner(const ComicDocument& comic, int unit) {
    int pending = -1;
    for (int j = 0; j < (int)comic.pages.size() && j <= unit + 1; ++j) {
        const auto& data = comic.pages[(size_t)j].data;
        int w = 0, h = 0;
        const auto& ref = comic.pages[(size_t)j];
        const bool wide = ref.pdfObject ? ref.pdfWide : imageInfo(data.data(), data.size(), &w, &h) && w > h;
        if (j == 0 || wide) {
            pending = -1;
        } else if (pending < 0) {
            pending = j;
        } else {
            if (pending == unit) return j;
            if (j == unit) return pending;
            pending = -1;
        }
    }
    return -1;
}

// Sheets the conversion makes from source image `unit` (with its partner
// when pages are joined).
ink_status_t comicUnit(const Request& r, const std::string& key,
                       const std::shared_ptr<const PreviewParse>& parsed, int unit,
                       int pageIndex, Bitmap8* out, int* count) {
    const ComicDocument& comic = *parsed->images;
    if (unit < 0 || unit >= (int)comic.pages.size() || !ComicSheets::validOptions(r.opts))
        return INK_ERR_INVALID_OPTIONS;
    auto& cache = PreviewCache::instance();
    const std::string unitKey = key + "|sheets|" + std::to_string(unit) + "|" + r.optionsJson;
    auto cached = cache.unit(unitKey);
    r.log->event("cache=comic hit=%d", cached != nullptr);
    if (!cached) {
        const uint64_t generation = cache.generation();
        auto fresh = std::make_shared<PreviewUnit>();
        auto decode = [&](int i, Bitmap8* bm) {
            const auto& ref = comic.pages[(size_t)i];
            std::vector<uint8_t> loaded;
#if DOCUCRAFT_HAS_PDFIN
            if (ref.pdfObject && !readPdfComicImage(r.input, ref, &loaded)) return false;
#endif
            const auto& data = ref.pdfObject ? loaded : ref.data;
            const bool ok = decodeToGrayOnWhite(data.data(), data.size(), bm);
            if (r.log->enabled()) {
                const auto* bytes = data.data();
                const size_t len = data.size();
                const char* format = isWebpImage(bytes, len) ? "webp" :
                    len >= 2 && bytes[0] == 0xff && bytes[1] == 0xd8 ? "jpeg" :
                    len >= 4 && std::memcmp(bytes, "\x89PNG", 4) == 0 ? "png" :
                    len >= 3 && std::memcmp(bytes, "GIF", 3) == 0 ? "gif" :
                    len >= 2 && std::memcmp(bytes, "BM", 2) == 0 ? "bmp" : "unknown";
                int w = bm->width, h = bm->height;
                const char* reason = ok ? "ok" : !len ? "empty" :
                    imageInfo(bytes, len, &w, &h) ? "pixels" : "header";
                r.log->event("comic.decode unit=%d ok=%d format=%s bytes=%zu size=%dx%d stage=%s",
                             i + 1, ok, format, len, w, h, reason);
            }
            return ok;
        };
        Bitmap8 page;
        if (!decode(unit, &page)) return INK_ERR_RENDER;
        if (!(r.opts.comicSkipBlank && comic.pages.size() > 1 && comicPageIsBlank(page))) {
            ComicSheets sheets(r.opts, [&](Bitmap8 sheet) {
                fresh->pages.push_back(std::move(sheet));
                return true;
            });
            bool ok = true;
            if (r.opts.comicSpread == 0 || unit == 0) {
                ok = sheets.placePage(std::move(page));
            } else {
                sheets.startAfter(1);
                int partner = spreadPartner(comic, unit);
                Bitmap8 other;
                if (partner >= 0 && !decode(partner, &other)) {
                    r.log->event("comic.partner unit=%d fallback=single", partner + 1);
                    partner = -1;
                }
                if (partner < 0) ok = sheets.placePage(std::move(page));
                else if (partner < unit) ok = sheets.placePage(std::move(other)) && sheets.placePage(std::move(page));
                else ok = sheets.placePage(std::move(page)) && sheets.placePage(std::move(other));
            }
            ok = ok && sheets.flushPending();
            if (currentJobCancelled()) return INK_ERR_CANCELLED;
            if (!ok) {
                r.log->event("comic.compose unit=%d failed", unit + 1);
                return INK_ERR_RENDER;
            }
        } else {
            r.log->event("comic.blank unit=%d skipped=1", unit + 1);
        }
        cache.storeUnit(unitKey, fresh, generation);
        cached = std::move(fresh);
    }
    const ink_status_t picked = pickPage((int)cached->pages.size(), pageIndex, count);
    if (picked != INK_OK || *count == 0) return picked;
    *out = cached->pages[(size_t)pageIndex];
    return INK_OK;
}
#endif

ink_status_t renderUnit(const Request& r, int unit, int pageIndex, Bitmap8* out, int* count) {
    if (lowerExt(r.input) == ".pdf" && !r.opts.comicMode) {
#if DOCUCRAFT_HAS_TEXT_MODE
        if (unit < 0) return INK_ERR_INVALID_OPTIONS;
        return r.opts.pdfMode == PdfMode::Raster ? pdfRasterUnit(r, unit, pageIndex, out, count)
                                                 : pdfTextUnit(r, unit, pageIndex, out, count);
#else
        return INK_ERR_INVALID_OPTIONS;
#endif
    }
    const std::string key = parseKey(r, r.opts);
    std::shared_ptr<const PreviewParse> parsed;
    const ink_status_t status = loadParse(r, r.opts, key, &parsed);
    if (status != INK_OK) return status;
#if DOCUCRAFT_HAS_COMIC && DOCUCRAFT_HAS_DITHER
    if (parsed->comic) return comicUnit(r, key, parsed, unit, pageIndex, out, count);
#endif
#if DOCUCRAFT_HAS_TEXT_MODE
    if (!parsed->comic) return flowUnit(r, r.opts, parsed->epub.partial ? key + "|opening" : key,
                                        parsed, unit, pageIndex, out, count);
#endif
    return INK_ERR_INVALID_OPTIONS;
}

#if DOCUCRAFT_HAS_TEXT_MODE
bool isPdfRaster(const Request& r) {
    return lowerExt(r.input) == ".pdf" && !r.opts.comicMode && r.opts.pdfMode == PdfMode::Raster;
}

// Book spread as the conversion applies it (prepareTextOptions); `eff`
// receives the leaf size and margins.
bool bookSpread(const Request& r, Options* eff) {
    if (!r.opts.splitLandscape || r.opts.comicMode) return false;
    *eff = r.opts;
    if (isBilingualJson(r.input)) eff->bilingual = true;
    prepareTextOptions(*eff, r.log);
    return eff->splitLandscape;
}

// One book-spread sheet. Page-image PDF: sheet `unit` holds source pages
// 2*unit and 2*unit+1, one page each. Other inputs: page `pageIndex` of a
// unit holds the unit's leaves 2*pageIndex and 2*pageIndex+1. The preview
// pairs leaves within a unit; the conversion pairs them across the book.
ink_status_t renderSheet(const Request& r, const Options& eff, int unit, int pageIndex,
                         Bitmap8* out, int* count) {
    Bitmap8 left, right;
    int leaves = 0, more = 0;
    ink_status_t status = INK_OK;
    if (isPdfRaster(r)) {
        int pages = 0;
        status = pdfPageCount(r.input, &pages);
        if (status != INK_OK) return status;
        if (unit < 0 || 2 * unit >= pages) return INK_ERR_INVALID_OPTIONS;
        status = renderUnit(r, 2 * unit, 0, &left, &leaves);
        if (status == INK_OK && 2 * unit + 1 < pages)
            status = renderUnit(r, 2 * unit + 1, 0, &right, &more);
        if (status != INK_OK) return status;
        const ink_status_t picked = pickPage(1, pageIndex, count);
        if (picked != INK_OK) return picked;
    } else {
        if (pageIndex < 0) return INK_ERR_INVALID_OPTIONS;
        status = renderUnit(r, unit, 2 * pageIndex, &left, &leaves);
        *count = (leaves + 1) / 2;
        if (status != INK_OK || leaves == 0) return status;
        if (2 * pageIndex + 1 < leaves) status = renderUnit(r, unit, 2 * pageIndex + 1, &right, &more);
        if (status != INK_OK) return status;
    }
    *out = joinSpreadLeaves(leaves > 0 ? &left : nullptr, more > 0 ? &right : nullptr, eff, isPdfRaster(r));
    return INK_OK;
}
#endif

ink_status_t outlineJson(const Request& r, std::string* text) {
    json units = json::array();
    const char* kind = "pages";
    auto addPages = [&](int pages) {
        for (int i = 0; i < pages; ++i)
            units.push_back({{"title", ""}, {"level", 1}, {"chars", 0}});
    };
    bool landscape = false, partial = false;
    int pagesPerUnit = 1, sourcePages = 0;
    if (lowerExt(r.input) == ".pdf" && !r.opts.comicMode) {
        int pages = 0;
        const ink_status_t status = pdfPageCount(r.input, &pages);
        if (status != INK_OK) return status;
#if DOCUCRAFT_HAS_TEXT_MODE
        // Page-image book spread: a unit is one sheet of two source pages.
        Options eff;
        if (isPdfRaster(r) && bookSpread(r, &eff)) pagesPerUnit = 2;
#endif
        sourcePages = pages;
        addPages((pages + pagesPerUnit - 1) / pagesPerUnit);
#if DOCUCRAFT_HAS_TEXT_MODE
        if (isPdfRaster(r) && pagesPerUnit == 1) landscape = pdfSourceMostlyLandscape(r.input, r.log);
#endif
    } else {
        std::shared_ptr<const PreviewParse> parsed;
        const ink_status_t status = loadParse(r, r.opts, parseKey(r, r.opts), &parsed);
        if (status != INK_OK) return status;
        if (parsed->comic) {
            addPages((int)parsed->images->pages.size());
            if (lowerExt(r.input) == ".pdf") {
                for (size_t i = 0; i < units.size(); ++i)
                    units[i]["sourcePage"] = parsed->images->pages[i].sourcePage;
            }
        } else {
#if DOCUCRAFT_HAS_TEXT_MODE
            partial = parsed->epub.partial;
            kind = "sections";
            const auto zh = lowerExt(r.input) == ".epub" ? r.opts.zhConvert : ZhConvert::None;
            for (const SourceSection& unit : parsed->units)
                units.push_back({{"title", convertZhUtf8(unit.title, zh)}, {"level", unit.level},
                                 {"chars", unitChars(*parsed->doc, unit)}});
#endif
        }
    }
    json root;
    root["kind"] = kind;
    if (partial) root["partial"] = true;
    root["landscape"] = landscape;
    if (pagesPerUnit > 1) {
        root["pagesPerUnit"] = pagesPerUnit;
        root["sourcePages"] = sourcePages;
    }
    root["units"] = std::move(units);
    *text = root.dump(-1, ' ', false, json::error_handler_t::replace);
    return INK_OK;
}

void copyRows(const Bitmap8& page, int width, int height, uint8_t* gray, size_t stride) {
    Bitmap8 fitted;
    const Bitmap8* src = &page;
    if (page.width != width || page.height != height) {
        scaleToFit(page, width, height, &fitted);
        src = &fitted;
    }
    for (int y = 0; y < height; ++y)
        std::memcpy(gray + (size_t)y * stride, src->pixels.data() + (size_t)y * width, (size_t)width);
}

}  // namespace

ink_status_t previewOutline(const char* input, const char* optionsJson, const char* jobId,
                            char** outJson, PreviewTrace trace) try {
    if (outJson) *outJson = nullptr;
    if (!input || !jobId || !outJson) return INK_ERR_INVALID_OPTIONS;
    CancelScope scope(jobId);
    PreviewLogger log(jobId, trace);
    Request r;
    ink_status_t status = makeRequest(input, optionsJson, jobId, &log, &r);
    std::string text;
    if (status == INK_OK) status = outlineJson(r, &text);
    if (currentJobCancelled()) return INK_ERR_CANCELLED;
    if (status != INK_OK) return status;
    auto* buffer = static_cast<char*>(std::malloc(text.size() + 1));
    if (!buffer) return INK_ERR_INTERNAL;
    std::memcpy(buffer, text.c_str(), text.size() + 1);
    *outJson = buffer;
    return INK_OK;
} catch (const std::exception&) {
    return INK_ERR_INTERNAL;
}

ink_status_t previewPage(const char* input, const char* optionsJson, const char* jobId,
                         int unit, int pageIndex, int width, int height,
                         uint8_t* gray, size_t stride, int* pageCount, PreviewTrace trace, int* fittedSize) try {
    if (pageCount) *pageCount = 0;
    if (!input || !jobId || !gray || !pageCount || !validSize(width, height) ||
        stride < (size_t)width || stride > SIZE_MAX / (size_t)height)
        return INK_ERR_INVALID_OPTIONS;
    CancelScope scope(jobId);
    PreviewLogger log(jobId, trace);
    Request r;
    ink_status_t status = makeRequest(input, optionsJson, jobId, &log, &r);
    Bitmap8 page;
    int count = 0;
#if DOCUCRAFT_HAS_TEXT_MODE
    Options spread;
    if (status == INK_OK && bookSpread(r, &spread))
        status = renderSheet(r, spread, unit, pageIndex, &page, &count);
    else
#endif
    if (status == INK_OK) status = renderUnit(r, unit, pageIndex, &page, &count);
    if (currentJobCancelled()) return INK_ERR_CANCELLED;
    *pageCount = count;
    if (status != INK_OK) return status;
    if (count == 0) {
        // Nothing to show: white rows.
        for (int y = 0; y < height; ++y) std::memset(gray + (size_t)y * stride, 255, (size_t)width);
        return INK_OK;
    }
    if (fittedSize) {
        const float scale = std::min((float)width / page.width, (float)height / page.height);
        fittedSize[0] = std::clamp((int)std::lround(page.width * scale), 1, width);
        fittedSize[1] = std::clamp((int)std::lround(page.height * scale), 1, height);
    }
    copyRows(page, width, height, gray, stride);
    return INK_OK;
} catch (const std::exception&) {
    return INK_ERR_INTERNAL;
}

}  // namespace docucraft
