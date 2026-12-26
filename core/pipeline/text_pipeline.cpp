#include "pipeline/text_pipeline.h"
#include "pipeline/text_fonts.h"
#include "pipeline/pipeline_utils.h"
#include "util/cancel.h"
#if DOCUCRAFT_HAS_MOBI
#include "parser/ebook_mobi_parser.h"
#endif
#include "encode/flate.h"
#include "pdf/page_image_dump.h"
#include "util/thread_pool.h"
#include "docucraft/presets.h"
#include "layout/horizontal_layout.h"
#include "layout/vertical_layout.h"
#include "parser/bilingual_parser.h"
#include "parser/md_parser.h"
#include "parser/text_normalizer.h"
#include "parser/txt_parser.h"
#include "parser/zh_convert.h"
#include "parser/pdf_parser.h"
#include "render/document_preview.h"
#include "render/page_raster.h"
#if DOCUCRAFT_HAS_DOCX
#include "parser/docx_parser.h"
#endif
#if DOCUCRAFT_HAS_EPUB
#include "parser/epub_parser.h"
#endif

#include <fstream>
#include <map>

namespace docucraft {

// Font files are read into memory once per conversion and shared by the
// layout face and every render worker's face. A face opened by path makes
// FreeType read each glyph outline from the file on FT_Load_Glyph; on
// Android's /storage/emulated/0 (FUSE) every such read is a slow round trip,
// and the glyph cache only removes the repeats, not the first load per worker.
FontBytes readFontFile(const std::string& path, Logger* log) {
    if (path.empty()) return nullptr;
    std::ifstream in(std::filesystem::u8path(path), std::ios::binary | std::ios::ate);
    if (!in) {
        if (log) log->log(LogLevel::Warn, "pipeline", ("cannot read font: " + path).c_str());
        return nullptr;
    }
    const std::streamsize size = in.tellg();
    if (size <= 0) return nullptr;
    auto buf = std::make_shared<std::vector<uint8_t>>((size_t)size);
    in.seekg(0);
    if (!in.read(reinterpret_cast<char*>(buf->data()), size)) return nullptr;
    return buf;
}

FontBytes wrapFontData(const std::vector<uint8_t>& data) {
    if (data.empty()) return nullptr;
    return std::make_shared<const std::vector<uint8_t>>(data);
}

LoadedFontBytes loadFontBytes(const Options& o, Logger* log) {
    LoadedFontBytes f;
    std::map<std::string, FontBytes> byPath;   // same file in two slots → one image
    auto pick = [&](const std::vector<uint8_t>& data, const std::string& path) -> FontBytes {
        if (!data.empty()) return wrapFontData(data);
        if (path.empty()) return nullptr;
        auto it = byPath.find(path);
        if (it != byPath.end()) return it->second;
        FontBytes bytes = readFontFile(path, log);
        byPath.emplace(path, bytes);
        return bytes;
    };
    f.regular  = pick(o.fontData, o.fontPath);
    f.bold     = pick(o.fontDataBold, o.fontPathBold);
    f.mono     = pick(o.fontDataMono, o.fontPathMono);
    f.sans     = pick(o.fontDataSans, o.fontPathSans);
    f.kai      = pick(o.fontDataKai, o.fontPathKai);
    f.fallback = pick(o.fontDataFallback, o.fontPathFallback);
    if (log) {
        size_t total = 0;
        for (const auto& kv : byPath) if (kv.second) total += kv.second->size();
        char msg[128];
        std::snprintf(msg, sizeof(msg), "fonts loaded into memory: %zu files, %.1f MB",
                      byPath.size(), total / 1048576.0);
        log->log(LogLevel::Info, "pipeline", msg);
    }
    return f;
}

ink_status_t parseInput(const std::filesystem::path& in, Document* doc,
                const Options& opts, Logger* log, const PdfOcrText* pdfOcr,
                EpubPreview* epubPreview) {
    std::string ext = lowerExt(in);
    bool parsed = false;
    if (isBilingualJson(in)) {
        // Already clean text in both languages: no indent folding, no
        // compact-text rules, no script conversion.
        return parseBilingual(in, doc, log) ? INK_OK : INK_ERR_PARSE;
    }
    if (ext == ".txt") {
        TxtMode mode = TxtMode::Normal;
        if (opts.preset == "fresh") mode = TxtMode::Poetry;
        else if (opts.preset == "web") mode = TxtMode::Web;
        parsed = parseTxt(in, doc, mode);
    } else if (ext == ".md" || ext == ".markdown") {
        parsed = parseMarkdown(in, doc);
#if DOCUCRAFT_HAS_EPUB
    } else if (ext == ".epub") {
        parsed = parseEpub(in, doc, log, epubPreview);
#endif
#if DOCUCRAFT_HAS_MOBI
    } else if (isMobiExtension(ext)) {
        const auto status = parseEbookMobi(in, doc, log);
        if (status != INK_OK) return status;
        parsed = true;
#endif
#if DOCUCRAFT_HAS_DOCX
    } else if (ext == ".docx") {
        const auto status = parseDocx(in, doc, log);
        if (status != INK_OK) return status;
        parsed = true;
#endif
#if DOCUCRAFT_HAS_PDFIN
    } else if (ext == ".pdf") {
        parsed = parsePdf(in, doc, log, pdfOcr, opts.pdfIgnoreText, opts.pdfPreviewSourcePage);
#endif
    } else {
        if (log) log->log(LogLevel::Error, "pipeline", "unsupported input extension");
        return INK_ERR_PARSE;
    }
    if (currentJobCancelled()) return INK_ERR_CANCELLED;
    if (!parsed) return INK_ERR_PARSE;

    // Source indentation in prose becomes the selected layout indent exactly
    // once. Markdown is syntax-aware and has already consumed its line starts.
    if (ext != ".md" && ext != ".markdown")
        normalizeSourceParagraphIndents(doc);
    if (currentJobCancelled()) return INK_ERR_CANCELLED;
    // EPUB preview caches source blocks and applies these transforms to
    // the selected section only. Export still transforms the whole document.
    if (epubPreview && ext == ".epub") return INK_OK;
    if (opts.preset == "web") normalizeCompactText(doc);
    if (opts.zhConvert != ZhConvert::None)
        convertDocumentZh(doc, opts.zhConvert);
    return currentJobCancelled() ? INK_ERR_CANCELLED : INK_OK;
}

// OCR text for PDF text reflow: recognized when pdfOcr asks for it; an
// earlier run's results (either PDF mode) are reused from the cache without
// asking. With pdfPreviewSourcePage only that page is read, first from the
// conversion cache and otherwise (pdfOcr) recognized into
// previewOcrCacheDir (previewOcrPlan). Sets *ocrKey (parse cache key suffix)
// when OCR text is used. False = cancelled.
bool loadPdfOcrForParse(const std::filesystem::path& input, const Options& useOpts,
                        const char* jobId, ink_progress_cb progressCb, void* progressUserdata,
                        Logger* log, PdfOcrText* out, std::string* ocrKey) {
    if (lowerExt(input) != ".pdf") return true;
    const std::string identity = pdfSourceIdentity(input, useOpts.sourceIdentity);
    const int hardware = std::max(1, (int)std::thread::hardware_concurrency());
    auto run = [&](PdfOcrRequest request, PdfOcrText* into) {
        request.threads = useOpts.threadCount > 0 ? useOpts.threadCount : std::min(4, hardware);
        request.jobId = jobId;
        request.progress = [&](int done, int total) {
            emit(progressCb, progressUserdata, jobId, INK_STAGE_OCR, total > 0 ? 100 * done / total : 100);
        };
        return preparePdfOcr(input, request, log, into);
    };
    if (const int page = useOpts.pdfPreviewSourcePage; page >= 0) {
        for (const auto& request : previewOcrPlan(useOpts, identity, page)) {
            if (out->count(page)) break;
            if (!request.compute && !pdfOcrCacheExists(request.cacheDir, identity)) continue;
            PdfOcrText found;
            if (!run(request, &found)) return false;
            if (auto it = found.find(page); it != found.end()) (*out)[page] = std::move(it->second);
        }
        if (out->count(page)) *ocrKey = "|ocr|" + std::to_string(page);
        return true;
    }
    PdfOcrRequest request;
    request.compute = useOpts.pdfOcr;
    request.ignoreText = useOpts.pdfIgnoreText;
    request.identity = identity;
    request.cacheDir = pdfOcrCacheDir(useOpts.ocrCacheDir);
    if (request.compute || pdfOcrCacheExists(request.cacheDir, request.identity)) {
        if (!run(request, out)) return false;
        // Two partial caches can cover different pages of the same source.
        *ocrKey = "|ocr";
        for (const auto& entry : *out)
            *ocrKey += "|" + std::to_string(entry.first);
    }
    return true;
}

void checkNotePagesAgainstDivider(const LayoutResult& layout, const Options& opts,
                                  Logger* log) {
    if (opts.preset != "note" || !log) return;
    const auto region = opts.noteRegion();
    const bool stacked = region.stacked;
    int crossed = 0, first = -1;
    for (size_t i = 0; i < layout.pages.size(); ++i) {
        const auto& page = layout.pages[i];
        bool over = false;
        for (const auto& g : page.glyphs) {
            const float pos = stacked ? g.y : g.x;
            if (region.crosses(pos, pos)) { over = true; break; }
        }
        for (const auto& im : page.images) {
            if (stacked ? region.crosses(im.y, im.y + im.h) : region.crosses(im.x, im.x + im.w)) over = true;
        }
        if (over) {
            ++crossed;
            if (first < 0) first = (int)i + 1;
        }
    }
    if (crossed > 0) {
        char msg[128];
        std::snprintf(msg, sizeof(msg),
                      "note divider crossed on %d page(s), first page %d", crossed, first);
        log->log(LogLevel::Warn, "pipeline", msg);
    }
}

bool applyCssPageMargins(const Document& doc, Options* opts) {
    // CSS body margin+padding (EPUB): add on top of user page margins,
    // capped at 15% of the page dimension per side so a pathological
    // stylesheet can't crush the content area.
    if (!doc.hasCssPageMargin) return false;
    auto addCap = [&](int* margin, float em, int pageDim) {
        int add = (int)(em * opts->fontSize);
        int cap = pageDim * 15 / 100;
        *margin += std::min(add, cap);
    };
    addCap(&opts->marginTop,    doc.cssPageMarginEm[0], opts->pageHeight);
    addCap(&opts->marginRight,  doc.cssPageMarginEm[1], opts->pageWidth);
    addCap(&opts->marginBottom, doc.cssPageMarginEm[2], opts->pageHeight);
    addCap(&opts->marginLeft,   doc.cssPageMarginEm[3], opts->pageWidth);
    return true;
}

void prepareTextOptions(Options& effOpts, Logger* log) {
    // Frontends rarely pass a monospace face (the Android app never does), so
    // `font-family: monospace` text (Gutenberg .pgmonospaced verse, <pre>,
    // <code>) fell back to the body font. MuPDF's built-in Nimbus Mono is the
    // default; CJK and other missing glyphs still use the per-script fallback.
    if (effOpts.fontPathMono.empty() && effOpts.fontDataMono.empty()) {
        if (fz_context* fctx = fz_new_context(nullptr, nullptr, 0)) {
            int len = 0;
            const unsigned char* data = fz_lookup_base14_font(fctx, "Courier", &len);
            if (data && len > 0) effOpts.fontDataMono.assign(data, data + len);
            fz_drop_context(fctx);
        }
    }
    // Bilingual input (.bilingual.json) is always laid out horizontally. With
    // the two-column pairing a book spread would halve the columns again;
    // the stacked arrangement is a single column and keeps it.
    if (effOpts.bilingual) {
        effOpts.orientation = Orientation::HorizontalLtr;
        if (effOpts.splitLandscape && effOpts.bilingualSideBySide()) {
            effOpts.splitLandscape = false;
            log->log(LogLevel::Info, "pipeline", "bilingual: splitLandscape ignored");
        }
    }
    // Ruled pages use one continuous baseline grid. Paragraph spacing is an
    // additive gap on top of line-height, so fold it into the grid while the
    // ruling option is active. The caller's stored value remains untouched and
    // becomes effective again when ruling is disabled.
    if (effOpts.drawRuling && effOpts.orientation == Orientation::HorizontalLtr)
        effOpts.paragraphSpacing = 0.0;
    applyBookSpread(&effOpts, log);
}

ink_status_t runTextPipeline(const std::filesystem::path& input,
                         const std::filesystem::path& output,
                         const Options& opts, const char* jobId,
                         ink_progress_cb progressCb, void* progressUserdata,
                         Logger* log, ConvertSession& session) {
    Options effOpts = opts;
    const Options& useOpts = effOpts;
    if (opts.fontPath.empty() && opts.fontData.empty()) {
        log->log(LogLevel::Error, "pipeline", "options.fontPath or fontData is required");
        return INK_ERR_INVALID_OPTIONS;
    }

    // ── OCR (PDF pages without a text layer) ────────────────────────────
    // Recognized when pdfOcr asks for it; an earlier run's results (either
    // PDF mode) are reused from the cache without asking.
    std::string ocrKey;
#if DOCUCRAFT_HAS_PDFIN
    PdfOcrText pdfOcrText;
    if (!loadPdfOcrForParse(input, useOpts, jobId, progressCb, progressUserdata, log,
                            &pdfOcrText, &ocrKey))
        return INK_ERR_CANCELLED;
    const PdfOcrText* pdfOcrForParse = &pdfOcrText;
#else
    const PdfOcrText* pdfOcrForParse = nullptr;
#endif

    // ── Parse ─────────────────────────────────────────────────────────────
    const std::string pKey = session.fileKey + "|" + parseFingerprint(input, useOpts) + ocrKey;
    if (!(session.kind == SessionKind::Text && session.parseKey == pKey &&
          session.text && !session.text->blocks.empty())) {
        emit(progressCb, progressUserdata, jobId, INK_STAGE_PARSE, 0);
        if (currentJobCancelled()) return INK_ERR_CANCELLED;
        Document parsed;
        const auto parseStatus = parseInput(input, &parsed, useOpts, log, pdfOcrForParse);
        // Parsers stop early on cancel and leave a partial document behind;
        // it must not reach the session cache.
        if (jobCancelled(jobId)) {
            log->log(LogLevel::Info, "pipeline", "cancelled");
            return INK_ERR_CANCELLED;
        }
        if (parseStatus != INK_OK) {
            log->log(LogLevel::Error, "pipeline", "parse failed");
            return parseStatus;
        }
        session.kind = SessionKind::Text;
        session.parseKey = pKey;
        session.layoutKey.clear();
        session.text = std::make_shared<Document>(std::move(parsed));
        session.layout = {};
#if DOCUCRAFT_HAS_COMIC
        session.comic = {};
#endif
#if DOCUCRAFT_HAS_PDFIN
        session.epub.reset();
#endif
    } else {
        log->log(LogLevel::Info, "pipeline", "text parse cache hit");
    }
    const Document& doc = *session.text;
    if (doc.blocks.empty()) {
        log->log(LogLevel::Warn, "pipeline", "document has no blocks");
    }

    if (applyCssPageMargins(doc, &effOpts))
        log->log(LogLevel::Info, "pipeline", "applied CSS body page margins");
    emit(progressCb, progressUserdata, jobId, INK_STAGE_PARSE, 100);

    // ── Fonts ────────────────────────────────────────────────────────────
    // One in-memory image per font file, shared by this layout face and the
    // render workers' faces below.
    if (currentJobCancelled()) return INK_ERR_CANCELLED;
    const LoadedFontBytes fontBytes = loadFontBytes(useOpts, log);
    std::vector<FontBytes> embeddedBytes;
    embeddedBytes.reserve(doc.embeddedFonts.size());
    for (const auto& ef : doc.embeddedFonts) embeddedBytes.push_back(wrapFontData(ef.bytes));

    TextFonts layoutFonts;
    if (!openTextFonts(fontBytes, doc, embeddedBytes, log, &layoutFonts)) {
        log->log(LogLevel::Error, "pipeline", "failed to open regular font");
        return INK_ERR_RENDER;
    }
    const FontSet& fonts = layoutFonts.set;

    // ── Layout ───────────────────────────────────────────────────────────
    const std::string lKey = pKey + "|" + layoutFingerprint(useOpts);
    if (!(session.layoutKey == lKey && session.layout && !session.layout->pages.empty())) {
        emit(progressCb, progressUserdata, jobId, INK_STAGE_LAYOUT, 0);
        LayoutResult built;
        if (useOpts.orientation == Orientation::VerticalRtl) {
#if DOCUCRAFT_HAS_VERTICAL_LAYOUT
            VerticalLayout vl(useOpts, fonts, log);
            built = vl.run(doc);
#else
            HorizontalLayout hl(useOpts, fonts, log);
            built = hl.run(doc);
#endif
        } else {
            HorizontalLayout hl(useOpts, fonts, log);
            built = hl.run(doc);
        }
        // Layout polls the cancel mark between blocks and returns a partial
        // result; don't cache it.
        if (jobCancelled(jobId)) {
            log->log(LogLevel::Info, "pipeline", "cancelled");
            return INK_ERR_CANCELLED;
        }
        if (built.pages.empty() && std::any_of(doc.blocks.begin(), doc.blocks.end(),
                [](const auto& b) { return b.kind == BlockKind::Table; })) {
            log->log(LogLevel::Error, "pipeline", "table could not fit within page margins");
            return INK_ERR_LAYOUT;
        }
        checkNotePagesAgainstDivider(built, useOpts, log);
        session.layout = std::make_shared<LayoutResult>(std::move(built));
        session.layoutKey = lKey;
    } else {
        log->log(LogLevel::Info, "pipeline", "text layout cache hit");
    }
    const LayoutResult& layout = *session.layout;
    emit(progressCb, progressUserdata, jobId, INK_STAGE_LAYOUT, 100);
    if (layout.pages.empty()) {
        log->log(LogLevel::Warn, "pipeline", "layout produced no pages");
    }
    {
        size_t totalGlyphs = 0, totalLines = 0, totalSpans = 0;
        for (const auto& p : layout.pages) {
            totalGlyphs += p.glyphs.size();
            totalLines  += p.lines.size();
            totalSpans  += p.textSpans.size();
        }
        char buf[256];
        std::snprintf(buf, sizeof(buf),
            "layout done: blocks=%zu pages=%zu glyphs=%zu lines=%zu spans=%zu",
            doc.blocks.size(), layout.pages.size(),
            totalGlyphs, totalLines, totalSpans);
        log->log(LogLevel::Info, "pipeline", buf);
    }

    // ── Render + Encode + PDF ────────────────────────────────────────────
    emit(progressCb, progressUserdata, jobId, INK_STAGE_RENDER, 0);
#if !DOCUCRAFT_HAS_PARALLEL
    PageRaster raster(useOpts, fonts, log);
#endif

    if (currentJobCancelled()) return INK_ERR_CANCELLED;
    StreamingPdfWriter pdf(output, pdfSheetWidth(useOpts), useOpts.pageHeight, log);
    if (!pdf.open()) {
        log->log(LogLevel::Error, "pipeline", "pdf open failed");
        return INK_ERR_WRITE_OUTPUT;
    }
    pdf.setMetadata(doc.title, doc.author);
    pdf.setReversedPageLabels(useOpts.reversePages);
    // Test aid (Options::pageImageDir). Declared before the render pool so
    // the pool joins, and every queued save() ends, before its destructor.
    auto pageImages = PageImageDump::create(useOpts, output, input, log);
    if (pageImages) pdf.setFileId(pageImages->id());

    const int pageCount = (int)layout.pages.size();
    SpreadSink sink = makeSpreadSink(pdf, useOpts);

#if DOCUCRAFT_HAS_PARALLEL
    const int threads = renderWorkers(useOpts, std::max(1, pageCount));
    const int maxInflight = std::max(1, threads * 2);
    {
        char msg[128];
        std::snprintf(msg, sizeof(msg),
                      "legacy parallel render: workers=%d window=%d pages=%d",
                      threads, maxInflight, pageCount);
        log->log(LogLevel::Info, "pipeline", msg);
    }
    struct FontBundle {
        FontFace regular, bold, mono, sans, kai, fallback;
        std::vector<std::unique_ptr<FontFace>> embedded;
        FontSet set;
    };
    // Each worker gets its own FT_Face (FreeType faces are not thread-safe)
    // over the shared file images loaded above.
    auto openShared = [](FontFace* face, const FontBytes& bytes) {
        return bytes && face->openFromMemory(bytes);
    };
    std::vector<std::unique_ptr<FontBundle>> bundles;
    bundles.reserve((size_t)threads);
    for (int i = 0; i < threads; ++i) {
        auto b = std::make_unique<FontBundle>();
        if (!openShared(&b->regular, fontBytes.regular)) {
            log->log(LogLevel::Error, "pipeline", "worker font open failed");
            return INK_ERR_RENDER;
        }
        openShared(&b->bold, fontBytes.bold);
        openShared(&b->mono, fontBytes.mono);
        openShared(&b->sans, fontBytes.sans);
        openShared(&b->kai, fontBytes.kai);
        openShared(&b->fallback, fontBytes.fallback);
        b->set.regular = &b->regular;
        b->set.bold = b->bold.isOpen() ? &b->bold : nullptr;
        b->set.mono = b->mono.isOpen() ? &b->mono : nullptr;
        b->set.sans = b->sans.isOpen() ? &b->sans : nullptr;
        b->set.kai = b->kai.isOpen() ? &b->kai : nullptr;
        b->set.fallback = b->fallback.isOpen() ? &b->fallback : nullptr;
        b->set.families = fonts.families;
        for (size_t n = 0; n < doc.embeddedFonts.size()
                        && n < (size_t)kMaxEmbeddedFonts; ++n) {
            auto ef = std::make_unique<FontFace>();
            if (embeddedBytes[n] && ef->openFromMemory(embeddedBytes[n]))
                b->set.embedded[n] = ef.get();
            b->embedded.push_back(std::move(ef));
        }
        bundles.push_back(std::move(b));
    }
    std::mutex bmu;
    std::condition_variable bcv;
    std::queue<FontBundle*> freeBundles;
    for (auto& b : bundles) freeBundles.push(b.get());

    struct EncodedPage {
        bool ok = false;
        std::vector<uint8_t> jpeg;
        StreamingPdfWriter::ImageCodec codec = StreamingPdfWriter::ImageCodec::Jpeg;
    };
    std::atomic<uint64_t> rasterMs{0}, rasterCpuMs{0};
    std::atomic<uint64_t> encodeMs{0}, encodeCpuMs{0};
    // Where the raster time goes (microseconds, summed over workers).
    std::atomic<uint64_t> stClear{0}, stDecor{0}, stGlyphs{0}, stImages{0}, stTone{0}, stStroke{0};
    uint64_t pdfWriteMs = 0;
    int flatePages = 0, jpegPages = 0;
    log->log(LogLevel::Info, "pipeline", cpuProbe().c_str());
    const auto renderWallStart = std::chrono::steady_clock::now();
    std::vector<std::future<EncodedPage>> jobs((size_t)std::max(0, pageCount));
    ThreadPool pool(threads);
    auto submitPage = [&](int i) {
        jobs[(size_t)i] = pool.submit([&, i] {
            EncodedPage page;
            if (currentJobCancelled()) return page;
            FontBundle* b = nullptr;
            {
                std::unique_lock<std::mutex> lk(bmu);
                bcv.wait(lk, [&]{ return !freeBundles.empty(); });
                b = freeBundles.front();
                freeBundles.pop();
            }
            PageRaster lraster(useOpts, b->set, nullptr);
            RasterStageUs stages;
            lraster.setStageStats(&stages);
            Bitmap8 bm;
            const int outIdx = outputPageIndex0(i, pageCount, useOpts.reversePages);
            const int shiftDx = rightLeafShiftPx(useOpts, outIdx);
            const auto rasterStart = std::chrono::steady_clock::now();
            const uint64_t cpuStart = threadCpuMs();
            const bool rendered = lraster.render(layout.pages[(size_t)i], &bm,
                                                 &doc.images, pageCount, shiftDx);
            stClear.fetch_add(stages.clear, std::memory_order_relaxed);
            stDecor.fetch_add(stages.decor, std::memory_order_relaxed);
            stGlyphs.fetch_add(stages.glyphs, std::memory_order_relaxed);
            stImages.fetch_add(stages.images, std::memory_order_relaxed);
            stTone.fetch_add(stages.tone, std::memory_order_relaxed);
            stStroke.fetch_add(stages.stroke, std::memory_order_relaxed);
            const auto encodeStart = std::chrono::steady_clock::now();
            const uint64_t cpuMid = threadCpuMs();
            if (rendered && !currentJobCancelled())
                page.ok = encodePageImage(
                    bm, imageAreaFraction(layout.pages[(size_t)i], bm.width, bm.height),
                    useOpts, &page.jpeg, &page.codec);
            const auto encodeEnd = std::chrono::steady_clock::now();
            const uint64_t cpuEnd = threadCpuMs();
            rasterMs.fetch_add((uint64_t)std::chrono::duration_cast<std::chrono::milliseconds>(
                encodeStart - rasterStart).count(), std::memory_order_relaxed);
            encodeMs.fetch_add((uint64_t)std::chrono::duration_cast<std::chrono::milliseconds>(
                encodeEnd - encodeStart).count(), std::memory_order_relaxed);
            rasterCpuMs.fetch_add(cpuMid - cpuStart, std::memory_order_relaxed);
            encodeCpuMs.fetch_add(cpuEnd - cpuMid, std::memory_order_relaxed);
            if (rendered && pageImages && !currentJobCancelled())
                pageImages->save(outputPageIndex0(i, pageCount, useOpts.reversePages) + 1, bm);
            {
                std::lock_guard<std::mutex> lk(bmu);
                freeBundles.push(b);
            }
            bcv.notify_one();
            return page;
        });
    };
    int nextOut = 0;
    auto submitOut = [&](int outIdx) {
        submitPage(outputPageIndex0(outIdx, pageCount, useOpts.reversePages));
    };
    while (nextOut < pageCount && nextOut < maxInflight) submitOut(nextOut++);
    for (int out = 0; out < pageCount; ++out) {
        if (jobCancelled(jobId)) {
            if (log) log->log(LogLevel::Info, "pipeline", "cancelled");
            return INK_ERR_CANCELLED;
        }
        const int i = outputPageIndex0(out, pageCount, useOpts.reversePages);
        EncodedPage page = jobs[(size_t)i].get();
        if (currentJobCancelled()) return INK_ERR_CANCELLED;
        if (!page.ok || page.jpeg.empty()) {
            char emsg[128];
            std::snprintf(emsg, sizeof(emsg),
                "jpeg encode failed at page %d/%d (likely OOM)",
                i + 1, pageCount);
            log->log(LogLevel::Error, "pipeline", emsg);
            return INK_ERR_ENCODE;
        }
        auto legacyLinks = legacyLinksForPage(
            doc, layout, i, useOpts.orientation == Orientation::VerticalRtl);
        const int shiftDx = rightLeafShiftPx(useOpts, out);
        if (page.codec == StreamingPdfWriter::ImageCodec::FlateGray4) ++flatePages; else ++jpegPages;
        const auto pdfWriteStart = std::chrono::steady_clock::now();
        bool pushed = false;
        if (shiftDx > 0) {
            auto shiftedGlyphs = layout.pages[(size_t)i].glyphs;
            shiftGlyphsAndLinksLeft(&shiftedGlyphs, &legacyLinks, shiftDx);
            pushed = sink.push(std::move(page.jpeg), std::move(shiftedGlyphs),
                               std::move(legacyLinks), page.codec);
        } else {
            pushed = sink.push(std::move(page.jpeg), layout.pages[(size_t)i].glyphs,
                               std::move(legacyLinks), page.codec);
        }
        if (!pushed) {
            log->log(LogLevel::Error, "pipeline", "pdf write failed");
            return INK_ERR_WRITE_OUTPUT;
        }
        pdfWriteMs += (uint64_t)std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::steady_clock::now() - pdfWriteStart).count();
        emit(progressCb, progressUserdata, jobId, INK_STAGE_RENDER,
             100 * (out + 1) / std::max(1, pageCount));
        if (nextOut < pageCount) submitOut(nextOut++);
    }
    {
        const uint64_t wallMs = (uint64_t)std::chrono::duration_cast<
            std::chrono::milliseconds>(std::chrono::steady_clock::now() - renderWallStart).count();
        size_t cacheEntries = 0, cacheBytes = 0;
        uint64_t ftRenders = 0, ftRenderUs = 0;
        for (const auto& b : bundles)
            for (const FontFace* f : {&b->regular, &b->bold, &b->mono, &b->sans,
                                      &b->kai, &b->fallback}) {
                size_t e = 0, by = 0;
                uint64_t r = 0, us = 0;
                f->glyphCacheStats(&e, &by, &r, &us);
                cacheEntries += e;
                cacheBytes += by;
                ftRenders += r;
                ftRenderUs += us;
            }
        char msg[640];
        std::snprintf(msg, sizeof(msg),
                      "legacy render timing: wall=%llums raster=%llums (cpu %llums) "
                      "encode=%llums (cpu %llums) pdf-write=%llums "
                      "pages flate=%d jpeg=%d flate-backend=%s "
                      "glyph-cache=%zu entries %.1fMB over %d workers "
                      "raster-stages: clear=%llums decor=%llums glyphs=%llums "
                      "(freetype %llu renders %llums) images=%llums tone=%llums stroke=%llums",
                      (unsigned long long)wallMs,
                      (unsigned long long)rasterMs.load(std::memory_order_relaxed),
                      (unsigned long long)rasterCpuMs.load(std::memory_order_relaxed),
                      (unsigned long long)encodeMs.load(std::memory_order_relaxed),
                      (unsigned long long)encodeCpuMs.load(std::memory_order_relaxed),
                      (unsigned long long)pdfWriteMs,
                      flatePages, jpegPages, flateBackendName(),
                      cacheEntries, cacheBytes / 1048576.0, threads,
                      (unsigned long long)(stClear.load(std::memory_order_relaxed) / 1000),
                      (unsigned long long)(stDecor.load(std::memory_order_relaxed) / 1000),
                      (unsigned long long)(stGlyphs.load(std::memory_order_relaxed) / 1000),
                      (unsigned long long)ftRenders,
                      (unsigned long long)(ftRenderUs / 1000),
                      (unsigned long long)(stImages.load(std::memory_order_relaxed) / 1000),
                      (unsigned long long)(stTone.load(std::memory_order_relaxed) / 1000),
                      (unsigned long long)(stStroke.load(std::memory_order_relaxed) / 1000));
        log->log(LogLevel::Info, "pipeline", msg);
        log->log(LogLevel::Info, "pipeline", cpuProbe().c_str());
    }
#else
    for (int out = 0; out < pageCount; ++out) {
        if (jobCancelled(jobId)) {
            if (log) log->log(LogLevel::Info, "pipeline", "cancelled");
            return INK_ERR_CANCELLED;
        }
        const int i = outputPageIndex0(out, pageCount, useOpts.reversePages);
        const int shiftDx = rightLeafShiftPx(useOpts, out);
        Bitmap8 bm;
        if (!raster.render(layout.pages[i], &bm, &doc.images, pageCount, shiftDx)) {
            log->log(LogLevel::Error, "pipeline", "raster failed");
            return INK_ERR_RENDER;
        }
        if (pageImages) pageImages->save(out + 1, bm);
        std::vector<uint8_t> jpeg;
        StreamingPdfWriter::ImageCodec codec;
        if (!encodePageImage(bm, imageAreaFraction(layout.pages[i], bm.width, bm.height),
                             useOpts, &jpeg, &codec)) {
            char emsg[128];
            std::snprintf(emsg, sizeof(emsg),
                "page encode failed at page %d/%d (likely OOM)",
                i + 1, pageCount);
            log->log(LogLevel::Error, "pipeline", emsg);
            return INK_ERR_ENCODE;
        }
        auto legacyLinks = legacyLinksForPage(
            doc, layout, i, useOpts.orientation == Orientation::VerticalRtl);
        bool pushed = false;
        if (shiftDx > 0) {
            auto shiftedGlyphs = layout.pages[i].glyphs;
            shiftGlyphsAndLinksLeft(&shiftedGlyphs, &legacyLinks, shiftDx);
            pushed = sink.push(std::move(jpeg), std::move(shiftedGlyphs),
                               std::move(legacyLinks), codec);
        } else {
            pushed = sink.push(std::move(jpeg), layout.pages[i].glyphs,
                               std::move(legacyLinks), codec);
        }
        if (!pushed) {
            log->log(LogLevel::Error, "pipeline", "pdf write failed");
            return INK_ERR_WRITE_OUTPUT;
        }
        emit(progressCb, progressUserdata, jobId, INK_STAGE_RENDER,
             100 * (out + 1) / std::max(1, pageCount));
    }
#endif

    if (currentJobCancelled()) return INK_ERR_CANCELLED;
    if (!sink.finish()) {
        log->log(LogLevel::Error, "pipeline", "pdf write failed");
        return INK_ERR_WRITE_OUTPUT;
    }
    if (useOpts.embedBookmarks) {
        // Prefer imported outline from source document (PDF) if available;
        // then parsed EPUB navigation, then headings discovered during layout.
        // A near-empty EPUB nav (one "license" entry) loses to the headings
        // the layout found when those are clearly more complete.
        const auto epubOutline = epubOutlineForLayout(doc, layout);
        const bool headingsRicher = epubOutline.size() <= 2
            && layout.headings.size() >= 6;
        const auto pdfOutline = pdfOutlineForLayout(doc, layout);
        const auto& outlineSource = !doc.importedOutline.empty()
                                        ? pdfOutline
                                        : (!epubOutline.empty() && !headingsRicher
                                           ? epubOutline : layout.headings);
        for (const auto& a : outlineSource) {
            pdf.addOutline(a.title, a.level,
                           outlinePageIndex(useOpts, a.pageIndex0, pageCount));
        }
    }

    emit(progressCb, progressUserdata, jobId, INK_STAGE_PACKAGE, 50);
    if (currentJobCancelled()) return INK_ERR_CANCELLED;
    if (!pdf.close()) {
        log->log(LogLevel::Error, "pipeline", "pdf close failed");
        return INK_ERR_WRITE_OUTPUT;
    }
    if (pageImages) pageImages->finish(pdf, useOpts.splitLandscape ? 2 : 1);
    emit(progressCb, progressUserdata, jobId, INK_STAGE_PACKAGE, 100);
    return INK_OK;
}

bool openTextFonts(const LoadedFontBytes& bytes, const Document& doc,
                   const std::vector<FontBytes>& embeddedBytes, Logger* log, TextFonts* out) {
    auto open = [](FontFace& face, const FontBytes& data) -> FontFace* {
        return data && face.openFromMemory(data) ? &face : nullptr;
    };
    FontSet& set = out->set;
    set.regular = open(out->regular, bytes.regular);
    if (!set.regular) return false;
    set.bold = open(out->bold, bytes.bold);
    set.mono = open(out->mono, bytes.mono);
    set.sans = open(out->sans, bytes.sans);
    set.kai = open(out->kai, bytes.kai);
    set.fallback = open(out->fallback, bytes.fallback);
    out->embedded.reserve(doc.embeddedFonts.size());
    for (size_t i = 0; i < doc.embeddedFonts.size() && i < (size_t)kMaxEmbeddedFonts; ++i) {
        auto face = std::make_unique<FontFace>();
        const auto& src = doc.embeddedFonts[i];
        const bool opened = i < embeddedBytes.size() && embeddedBytes[i] && face->openFromMemory(embeddedBytes[i]);
        if (!opened) {
            if (log) log->log(LogLevel::Warn, "pipeline", ("cannot open embedded font: " + src.sourcePath).c_str());
            out->embedded.push_back(std::move(face));
            continue;
        }
        const FontSlot slot = embeddedSlot((int)i);
        set.embedded[i] = face.get();
        for (const auto& key : src.familyKeys) {
            auto it = std::find_if(set.families.begin(), set.families.end(),
                [&](const FamilyFontSlots& f) { return f.key == key; });
            if (it == set.families.end()) {
                FamilyFontSlots f;
                f.key = key;
                f.normal = slot;
                f.bold = slot;
                set.families.push_back(std::move(f));
            } else if (!src.italic) {
                // An italic face never replaces an upright one already bound
                // to this family (legacy layout has no italic slot).
                (src.bold ? it->bold : it->normal) = slot;
            }
        }
        out->embedded.push_back(std::move(face));
    }
    return true;
}

}  // namespace docucraft
