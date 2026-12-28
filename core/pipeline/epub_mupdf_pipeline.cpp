#include "pipeline/epub_mupdf_pipeline.h"
#include "pipeline/pipeline_utils.h"
#include "util/cancel.h"
#include "docucraft/presets.h"
#include "encode/flate.h"
#include "layout/epub_mupdf.h"
#include "pdf/page_image_dump.h"
#include "render/ruling_pattern.h"
#include "util/thread_pool.h"

#include <map>

namespace docucraft {

// Detect oversized blocks that extend into the handwriting area.
bool noteMupdfCrossesDivider(const std::vector<PlacedGlyph>& glyphs,
                             const std::vector<ImageRect>& imageRects,
                             const Options& opts, int, int) {
    if (opts.preset != "note") return false;
    const auto region = opts.noteRegion();
    for (const auto& g : glyphs) {
        const float pos = region.stacked ? g.y : g.x;
        if (!g.sourceUtf8.empty() && region.crosses(pos, pos)) return true;
    }
    for (const auto& r : imageRects)
        if (region.stacked ? region.crosses(r.y0, r.y1) : region.crosses(r.x0, r.x1)) return true;
    return false;
}

void logContrastSelection(Logger* log, const char* path, double setting,
                          const uint8_t (&lut)[256]) {
    if (!log) return;
    char msg[160];
    std::snprintf(msg, sizeof(msg),
        "%s contrast level=%.0f/20 lut[128]=%d lut[200]=%d lut[50]=%d",
        path, std::clamp(setting, -0.5, 1.0) * 20.0,
        lut[128], lut[200], lut[50]);
    log->log(LogLevel::Info, "pipeline", msg);
}

void finishMupdfPage(Bitmap8* bitmap, const std::vector<ImageRect>& pictures, const Options& opts,
                     const uint8_t (&textLut)[256], const uint8_t (&imageLut)[256], const Bitmap8* background,
                     const FooterStrip* footerLeft, const FooterStrip* footerRight,
                     int pageNumber, int totalPages) {
    applyContrastWithImageMask(bitmap->pixels.data(), bitmap->width, bitmap->height,
                               textLut, imageLut, pictures);
    if (opts.strokeExpand > 0.0) applyStrokeExpand(*bitmap, opts.strokeExpand, false);
    if (background)
        compositePageBackground(bitmap->pixels.data(), bitmap->width, bitmap->height,
                                background->pixels.data(), pictures);
    if (footerLeft && footerRight && totalPages > 0 &&
        (!opts.splitLandscape || (pageNumber & 1) != 0))
        drawFooterStrips(*bitmap, opts, *footerLeft, *footerRight,
                         opts.splitLandscape ? (pageNumber + 1) / 2 : pageNumber,
                         opts.splitLandscape ? (totalPages + 1) / 2 : totalPages);
    applyNightInvert(bitmap->pixels.data(), bitmap->width, bitmap->height, opts.whiteText);
}

void drawMupdfRuling(Bitmap8* bitmap, const std::vector<PlacedGlyph>& glyphs,
                     const Options& opts) {
    if (!bitmap || !opts.drawRuling || glyphs.empty()) return;

    struct Row {
        float baseline;
        float fontPx;
        int count;
        std::array<int, 16> fontCounts{};
    };
    const int contentRight = bitmap->width - opts.marginRight;
    const int contentBottom = bitmap->height - footerContentBottomInsetPx(opts);
    const float contentLeftF = (float)opts.marginLeft;
    const float contentRightF = (float)contentRight;
    const float contentWidthF = std::max(1.0f, contentRightF - contentLeftF);

    struct TextBlock {
        uint32_t id;
        float x0, y0, x1, y1;
        int glyphCount;
    };
    std::vector<TextBlock> textBlocks;
    for (const auto& glyph : glyphs) {
        if (glyph.textBlockId == 0xFFFFFFFFu) continue;
        auto it = std::find_if(textBlocks.begin(), textBlocks.end(),
            [&](const TextBlock& block) { return block.id == glyph.textBlockId; });
        if (it == textBlocks.end()) {
            textBlocks.push_back(TextBlock{glyph.textBlockId,
                                           glyph.blockX0, glyph.blockY0,
                                           glyph.blockX1, glyph.blockY1, 1});
        } else {
            it->x0 = std::min(it->x0, glyph.blockX0);
            it->y0 = std::min(it->y0, glyph.blockY0);
            it->x1 = std::max(it->x1, glyph.blockX1);
            it->y1 = std::max(it->y1, glyph.blockY1);
            ++it->glyphCount;
        }
    }

    // A right-side multi-line text block with simultaneous body text to its
    // left is a floated callout/column. Its text bbox sits inside the visual
    // card, so the exclusion begins one body em earlier at the card/gutter.
    struct RulingExclusion {
        std::vector<uint32_t> blockIds;
        float x0, y0, y1;
    };
    std::vector<RulingExclusion> exclusions;
    std::vector<uint32_t> groupedBlockIds;
    const float rowStep = (float)(opts.fontSize * opts.lineHeightMul);
    for (const auto& block : textBlocks) {
        const float blockW = block.x1 - block.x0;
        const float blockH = block.y1 - block.y0;
        const bool onRight = block.x0 >= contentLeftF + contentWidthF * 0.46f;
        const bool sideWidth = blockW <= contentWidthF * 0.52f;
        const bool multiLine = blockH >= rowStep * 1.45f && block.glyphCount >= 4;
        if (!onRight || !sideWidth || !multiLine) continue;

        if (std::find(groupedBlockIds.begin(), groupedBlockIds.end(), block.id)
            != groupedBlockIds.end()) continue;

        std::vector<uint32_t> groupIds{block.id};
        float groupX0 = block.x0;
        float groupX1 = block.x1;
        float groupY0 = block.y0;
        float groupY1 = block.y1;
        bool grew = true;
        while (grew) {
            grew = false;
            for (const auto& nearby : textBlocks) {
                if (std::find(groupIds.begin(), groupIds.end(), nearby.id)
                    != groupIds.end()) continue;
                const float nearbyW = nearby.x1 - nearby.x0;
                const bool nearbyRight = nearby.x0
                    >= contentLeftF + contentWidthF * 0.46f;
                if (!nearbyRight || nearbyW > contentWidthF * 0.52f) continue;
                const float overlapX = std::min(groupX1, nearby.x1)
                                     - std::max(groupX0, nearby.x0);
                const float minW = std::min(groupX1 - groupX0, nearbyW);
                const float gapY = nearby.y0 > groupY1 ? nearby.y0 - groupY1
                                 : groupY0 > nearby.y1 ? groupY0 - nearby.y1
                                 : 0.0f;
                if (overlapX < minW * 0.25f || gapY > rowStep * 1.35f) continue;
                groupIds.push_back(nearby.id);
                groupX0 = std::min(groupX0, nearby.x0);
                groupX1 = std::max(groupX1, nearby.x1);
                groupY0 = std::min(groupY0, nearby.y0);
                groupY1 = std::max(groupY1, nearby.y1);
                grew = true;
            }
        }

        bool hasBodyAtLeft = false;
        const float leftLimit = groupX0 - (float)opts.fontSize * 0.65f;
        for (const auto& glyph : glyphs) {
            if (glyph.sourceUtf8.empty()) continue;
            if (std::find(groupIds.begin(), groupIds.end(), glyph.textBlockId)
                != groupIds.end()) continue;
            if (glyph.y >= groupY0 - rowStep * 0.35f
                && glyph.y <= groupY1 + rowStep * 0.35f
                && glyph.x < leftLimit) {
                hasBodyAtLeft = true;
                break;
            }
        }
        if (!hasBodyAtLeft) continue;
        groupedBlockIds.insert(groupedBlockIds.end(), groupIds.begin(), groupIds.end());
        exclusions.push_back(RulingExclusion{std::move(groupIds),
            std::max(contentLeftF, groupX0 - (float)opts.fontSize),
            groupY0 - rowStep * 0.85f,
            groupY1 + rowStep * 0.85f});
    }

    // Build the body grid from the main-flow rows. Float text has its own
    // wrapping cadence and stays out of the row sampling while its geometry
    // still clips every guide drawn beside it.
    std::vector<Row> rows;
    for (const auto& glyph : glyphs) {
        if (glyph.sourceUtf8.empty() || glyph.fontPx <= 0.0f) continue;
        const bool inSideFloat = std::any_of(exclusions.begin(), exclusions.end(),
            [&](const RulingExclusion& exclusion) {
                return std::find(exclusion.blockIds.begin(), exclusion.blockIds.end(),
                                 glyph.textBlockId) != exclusion.blockIds.end();
            });
        if (inSideFloat) continue;
        const size_t fontIndex = std::min<size_t>((uint8_t)glyph.fontSlot, 15);
        const float tolerance = std::max(2.0f, glyph.fontPx * 0.25f);
        Row* match = nullptr;
        for (auto& row : rows) {
            if (std::abs(row.baseline - glyph.y) <= tolerance) {
                match = &row;
                break;
            }
        }
        if (match) {
            match->baseline = (match->baseline * match->count + glyph.y)
                            / (match->count + 1);
            match->fontPx = std::max(match->fontPx, glyph.fontPx);
            ++match->fontCounts[fontIndex];
            ++match->count;
        } else {
            Row row{};
            row.baseline = glyph.y;
            row.fontPx = glyph.fontPx;
            row.count = 1;
            row.fontCounts[fontIndex] = 1;
            rows.push_back(row);
        }
    }
    std::sort(rows.begin(), rows.end(),
              [](const Row& a, const Row& b) { return a.baseline < b.baseline; });
    struct GuideRow {
        float centreY;
        float fontPx;
        FontSlot fontSlot;
    };
    std::vector<GuideRow> guideRows;
    guideRows.reserve(rows.size());
    for (const auto& row : rows) {
        size_t dominant = 0;
        for (size_t slot = 1; slot < row.fontCounts.size(); ++slot) {
            if (row.fontCounts[slot] > row.fontCounts[dominant]) dominant = slot;
        }
        guideRows.push_back(GuideRow{row.baseline - row.fontPx * 0.35f,
                                     row.fontPx, (FontSlot)(uint8_t)dominant});
    }

    auto isRegularBodyRow = [&](const GuideRow& row) {
        const bool bodySlot = row.fontSlot == FontSlot::Regular
                           || row.fontSlot == FontSlot::Fallback;
        const float sizeTolerance = std::max(1.0f, (float)opts.fontSize * 0.08f);
        return bodySlot
            && std::abs(row.fontPx - (float)opts.fontSize) <= sizeTolerance;
    };
    auto sharesGridStep = [&](const GuideRow& upper, const GuideRow& lower) {
        if (!isRegularBodyRow(upper) || !isRegularBodyRow(lower)) return false;
        const float expected = (float)(opts.fontSize * opts.lineHeightMul);
        const float actual = lower.centreY - upper.centreY;
        const float tolerance = std::max(3.0f, expected * 0.16f);
        return std::abs(actual - expected) <= tolerance;
    };

    int lastRuleY = -1000;
    for (size_t i = 1; i < guideRows.size(); ++i) {
        const auto& upper = guideRows[i - 1];
        const auto& lower = guideRows[i];
        if (!sharesGridStep(upper, lower)) continue;
        const float step = lower.centreY - upper.centreY;
        const int lineY = (int)std::lround((upper.centreY + lower.centreY) * 0.5f);
        if (lineY < 0 || lineY >= contentBottom) continue;
        if (std::abs(lineY - lastRuleY) <= 1) continue;
        lastRuleY = lineY;
        const int inset = std::max(8, (int)std::lround(step * 0.08f));
        const int x0 = std::max(0, opts.marginLeft + inset);
        int x1 = std::min(bitmap->width, contentRight - inset);
        for (const auto& exclusion : exclusions) {
            if ((float)lineY >= exclusion.y0 && (float)lineY <= exclusion.y1)
                x1 = std::min(x1, (int)std::floor(exclusion.x0));
        }
        if (opts.rulingStyle != "dashed") {
            paintDottedRuling(bitmap->pixels.data(), bitmap->width, contentBottom, x0, x1, lineY, step);
            continue;
        }
        const int dot = std::max(2, (int)std::lround(step * 0.035f));
        const int gap = std::max(5, (int)std::lround(step * 0.09f));
        paintRulingPattern(bitmap->pixels.data(), bitmap->width, contentBottom,
                          x0, x1, lineY, dot, gap, 219, false, true);
    }
}

// EPUB via MuPDF's built-in HTML/EPUB layout engine (horizontal only).
// Returns INK_ERR_PARSE before any output is written so the caller can fall
// back to the legacy parser; any later failure is a real error.
ink_status_t runEpubMupdfPipeline(const std::filesystem::path& input,
                         const std::filesystem::path& output,
                         const Options& opts, const char* jobId,
                         ink_progress_cb progressCb, void* progressUserdata,
                         Logger* log, ConvertSession& session) {
    const std::string pKey = session.fileKey + "|" + parseFingerprint(input, opts);
    const std::string lKey = pKey + "|" + layoutFingerprint(opts);
    // The logger belongs to the current API call, never to the cached engine.
    struct ScopedLogger {
        ConvertSession& session;
        ~ScopedLogger() { if (session.epub) session.epub->setLogger(nullptr); }
    } scopedLogger{session};
    MupdfEpubEngine* engine = nullptr;
    if (session.kind == SessionKind::EpubMupdf && session.epub &&
        session.parseKey == pKey && session.layoutKey == lKey) {
        engine = session.epub.get();
        engine->setLogger(log);
        log->log(LogLevel::Info, "pipeline", "mupdf epub layout cache hit");
        emit(progressCb, progressUserdata, jobId, INK_STAGE_PARSE, 100);
        emit(progressCb, progressUserdata, jobId, INK_STAGE_LAYOUT, 100);
    } else {
        emit(progressCb, progressUserdata, jobId, INK_STAGE_PARSE, 0);
        if (currentJobCancelled()) return INK_ERR_CANCELLED;
        session.epub = std::make_shared<MupdfEpubEngine>();
        if (!session.epub->open(input, opts, log)) {
            session.epub.reset();
            return INK_ERR_PARSE;   // open/layout failed → legacy fallback
        }
        engine = session.epub.get();
        session.kind = SessionKind::EpubMupdf;
        session.parseKey = pKey;
        session.layoutKey = lKey;
        session.text = {};
        session.layout = {};
#if DOCUCRAFT_HAS_COMIC
        session.comic = {};
#endif
        emit(progressCb, progressUserdata, jobId, INK_STAGE_PARSE, 100);
        emit(progressCb, progressUserdata, jobId, INK_STAGE_LAYOUT, 100);
    }
    if (jobCancelled(jobId)) {
        log->log(LogLevel::Info, "pipeline", "cancelled");
        return INK_ERR_CANCELLED;
    }

    // Contrast is an absolute 0..20 selection. Level 2 is gamma 2; the
    // selected level is not stacked on top of an unconditional baseline.
    uint8_t contrastLut[256];
    buildContrastLut(opts.contrastBoost, contrastLut);
    logContrastSelection(log, "mupdf-epub", opts.contrastBoost, contrastLut);
    // Placed illustrations use their own (typically much gentler) curve so a
    // high text dark-enhancement does not crush light-novel plates.
    uint8_t imageLut[256];
    buildImageContrastLut(opts.imageContrastBoost, imageLut);
    logContrastSelection(log, "mupdf-epub-img", opts.imageContrastBoost, imageLut);
    const Bitmap8* pageBackground = engine->pageBackground();
    if (opts.syntheticBold)
        log->log(LogLevel::Warn, "pipeline",
                 "mupdf epub path: syntheticBold not supported, ignored");

    StreamingPdfWriter pdf(output, pdfSheetWidth(opts), opts.pageHeight, log);
    if (!pdf.open()) {
        log->log(LogLevel::Error, "pipeline", "pdf open failed");
        return INK_ERR_WRITE_OUTPUT;
    }
    pdf.setMetadata(engine->title, engine->author);
    pdf.setReversedPageLabels(opts.reversePages);
    // Test aid (Options::pageImageDir). Declared before the render pool so
    // the pool joins, and every queued save() ends, before its destructor.
    auto pageImages = PageImageDump::create(opts, output, input, log);
    if (pageImages) pdf.setFileId(pageImages->id());

    const int pageCount = engine->pageCount();
    auto mapEpubLinkTargets = [&](std::vector<PdfLink>* links) {
        if (!links) return;
        for (auto& link : *links) {
            if (link.targetPage0 < 0 || link.targetPage0 >= pageCount) continue;
            const int outputPage = outputPageIndex0(
                link.targetPage0, pageCount, opts.reversePages);
            link.targetPage0 = opts.splitLandscape ? outputPage / 2 : outputPage;
        }
    };
    SpreadSink sink = makeSpreadSink(pdf, opts);
    emit(progressCb, progressUserdata, jobId, INK_STAGE_RENDER, 0);

    // Footer faces: opened once on this owning thread. Worker paths only blit
    // pre-rendered strips — FreeType faces are not thread-safe, so no worker
    // ever touches these.
    FontFace footerRegular, footerFallback;
    FontFace* footerReg = nullptr;
    FontFace* footerFb  = nullptr;
    if (opts.footerProgress) {
        const bool regOk = !opts.fontData.empty()
            ? footerRegular.openFromMemory(opts.fontData.data(), opts.fontData.size())
            : footerRegular.open(opts.fontPath);
        const bool fbOk = !opts.fontDataFallback.empty()
            ? footerFallback.openFromMemory(opts.fontDataFallback.data(),
                                            opts.fontDataFallback.size())
            : (!opts.fontPathFallback.empty()
               && footerFallback.open(opts.fontPathFallback));
        footerReg = regOk ? &footerRegular : nullptr;
        footerFb  = fbOk ? &footerFallback : nullptr;
        if (!footerReg)
            log->log(LogLevel::Warn, "pipeline",
                     "footerProgress: no usable font; footer disabled");
    }

    std::atomic<int> noteOverflowPages{0};
#if DOCUCRAFT_HAS_PARALLEL
    // EPUB pages are first recorded as display lists on the document-owning
    // thread. Workers replay those immutable lists through dedicated
    // fz_clone_context instances and JPEG-encode them; PDF assembly remains
    // ordered and streaming. The small submission window keeps at most two
    // prepared pages per worker in memory rather than a whole 500-page book.
    struct RenderedPage {
        bool rendered = false;
        bool encoded = false;
        std::vector<uint8_t> jpeg;
        StreamingPdfWriter::ImageCodec codec = StreamingPdfWriter::ImageCodec::Jpeg;
        std::vector<PlacedGlyph> glyphs;
        std::vector<PdfLink> links;
    };
    struct PreparedPage {
        std::shared_ptr<MupdfEpubEngine::PageDisplayList> displayList;
        std::vector<PdfLink> links;
        FooterStrip footerLeft, footerRight;   // pre-rendered on the owning thread
    };
    const int workers = renderWorkers(opts, pageCount);
    const int maxInflight = std::max(1, workers * 2);
    {
        char msg[128];
        std::snprintf(msg, sizeof(msg),
                      "mupdf epub parallel render: workers=%d window=%d pages=%d",
                      workers, maxInflight, pageCount);
        log->log(LogLevel::Info, "pipeline", msg);
    }

    std::atomic<uint64_t> rasterMs{0}, rasterCpuMs{0};
    std::atomic<uint64_t> jpegMs{0}, jpegCpuMs{0};
    uint64_t prepareMs = 0;
    uint64_t pdfWriteMs = 0;
    int flatePages = 0, jpegPages = 0;
    log->log(LogLevel::Info, "pipeline", cpuProbe().c_str());
    const auto renderWallStart = std::chrono::steady_clock::now();
    std::vector<std::future<RenderedPage>> jobs((size_t)pageCount);
    ThreadPool pool(workers);
    auto submitPage = [&](int pageIndex0) {
        // Reflowable EPUB documents mutate internal state while loading a page.
        // Only workers replay the immutable list for pixels, text and images.
        auto prepared = std::make_shared<PreparedPage>();
        const auto prepareStart = std::chrono::steady_clock::now();
        prepared->displayList = engine->preparePage(pageIndex0);
        engine->links(pageIndex0, &prepared->links);
        if (footerReg) {
            // FreeType work stays on this owning thread; workers only blit.
            const double fp = footerFontPx(opts);
            std::string left, right;
            formatFooterLabels(opts.splitLandscape ? pageIndex0 / 2 + 1 : pageIndex0 + 1,
                               opts.splitLandscape ? (pageCount + 1) / 2 : pageCount, &left, &right);
            prepared->footerLeft = renderFooterStrip(
                left, fp, false, footerReg, footerFb, false);
            prepared->footerRight = renderFooterStrip(
                right, fp, false, footerReg, footerFb, true);
        }
        prepareMs += (uint64_t)std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::steady_clock::now() - prepareStart).count();
        jobs[(size_t)pageIndex0] = pool.submit([&, prepared, pageIndex0] {
            RenderedPage page;
            if (currentJobCancelled() || !prepared->displayList) return page;
            thread_local std::unique_ptr<MupdfEpubEngine::PageRenderer> renderer;
            if (!renderer) renderer = engine->createPageRenderer();

            thread_local Bitmap8 bitmap;
            std::vector<ImageRect> imageRects;
            const auto rasterStart = std::chrono::steady_clock::now();
            const uint64_t rasterCpuStart = threadCpuMs();
            auto* glyphs = (opts.embedTextLayer || opts.drawRuling) ? &page.glyphs : nullptr;
            if (!renderer || !renderer->renderPage(*prepared->displayList, &bitmap,
                                                   &imageRects, glyphs))
                return page;
            rasterMs.fetch_add((uint64_t)std::chrono::duration_cast<
                std::chrono::milliseconds>(std::chrono::steady_clock::now() - rasterStart).count(),
                std::memory_order_relaxed);
            rasterCpuMs.fetch_add(threadCpuMs() - rasterCpuStart, std::memory_order_relaxed);
            if (currentJobCancelled()) return page;
            page.rendered = true;
            page.links = std::move(prepared->links);
            if (noteMupdfCrossesDivider(page.glyphs, imageRects, opts,
                                        bitmap.width, bitmap.height))
                noteOverflowPages.fetch_add(1, std::memory_order_relaxed);
            drawMupdfRuling(&bitmap, page.glyphs, opts);
            const int outIdx = outputPageIndex0(pageIndex0, pageCount, opts.reversePages);
            const int shiftDx = rightLeafShiftPx(opts, outIdx);
            if (shiftDx > 0) {
                shiftBitmapLeftForSpread(bitmap, shiftDx, &imageRects, opts.preset == "note");
                shiftGlyphsAndLinksLeft(&page.glyphs, &page.links, shiftDx);
            }
            finishMupdfPage(&bitmap, imageRects, opts, contrastLut, imageLut, pageBackground,
                            footerReg ? &prepared->footerLeft : nullptr,
                            footerReg ? &prepared->footerRight : nullptr,
                            pageIndex0 + 1, pageCount);
            if (currentJobCancelled()) return page;
            if (pageImages)
                pageImages->save(outIdx + 1, bitmap);
            const auto jpegStart = std::chrono::steady_clock::now();
            const uint64_t jpegCpuStart = threadCpuMs();
            page.encoded = encodePageImage(bitmap,
                                           imageAreaFraction(imageRects, bitmap.width, bitmap.height),
                                           opts,
                                           &page.jpeg, &page.codec);
            jpegMs.fetch_add((uint64_t)std::chrono::duration_cast<
                std::chrono::milliseconds>(std::chrono::steady_clock::now() - jpegStart).count(),
                std::memory_order_relaxed);
            jpegCpuMs.fetch_add(threadCpuMs() - jpegCpuStart, std::memory_order_relaxed);
            return page;
        });
    };

    int nextOut = 0;
    auto submitOut = [&](int outIdx) {
        if (!currentJobCancelled()) submitPage(outputPageIndex0(outIdx, pageCount, opts.reversePages));
    };
    while (nextOut < pageCount && nextOut < maxInflight) submitOut(nextOut++);
    for (int out = 0; out < pageCount; ++out) {
        if (jobCancelled(jobId)) {
            if (log) log->log(LogLevel::Info, "pipeline", "cancelled");
            return INK_ERR_CANCELLED;
        }
        const int i = outputPageIndex0(out, pageCount, opts.reversePages);
        RenderedPage page = jobs[(size_t)i].get();
        if (currentJobCancelled()) return INK_ERR_CANCELLED;
        if (page.codec == StreamingPdfWriter::ImageCodec::FlateGray4) ++flatePages; else ++jpegPages;
        if (!page.rendered) {
            log->log(LogLevel::Error, "pipeline", "mupdf render failed");
            return INK_ERR_RENDER;
        }
        if (!page.encoded || page.jpeg.empty()) {
            char emsg[128];
            std::snprintf(emsg, sizeof(emsg),
                          "jpeg encode failed at page %d/%d (likely OOM)",
                          i + 1, pageCount);
            log->log(LogLevel::Error, "pipeline", emsg);
            return INK_ERR_ENCODE;
        }
        const auto pdfWriteStart = std::chrono::steady_clock::now();
        mapEpubLinkTargets(&page.links);
        if (!sink.push(std::move(page.jpeg), std::move(page.glyphs), std::move(page.links),
                       page.codec)) {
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
        char msg[384];
        std::snprintf(msg, sizeof(msg),
                      "mupdf epub render timing: wall=%llums prepare=%llums "
                      "raster+text=%llums (cpu %llums) encode=%llums (cpu %llums) pdf-write=%llums "
                      "pages flate=%d jpeg=%d flate-backend=%s",
                      (unsigned long long)wallMs,
                      (unsigned long long)prepareMs,
                      (unsigned long long)rasterMs.load(std::memory_order_relaxed),
                      (unsigned long long)rasterCpuMs.load(std::memory_order_relaxed),
                      (unsigned long long)jpegMs.load(std::memory_order_relaxed),
                      (unsigned long long)jpegCpuMs.load(std::memory_order_relaxed),
                      (unsigned long long)pdfWriteMs,
                      flatePages, jpegPages, flateBackendName());
        log->log(LogLevel::Info, "pipeline", msg);
        log->log(LogLevel::Info, "pipeline", cpuProbe().c_str());
    }
#else
    for (int out = 0; out < pageCount; ++out) {
        if (jobCancelled(jobId)) {
            if (log) log->log(LogLevel::Info, "pipeline", "cancelled");
            return INK_ERR_CANCELLED;
        }
        const int i = outputPageIndex0(out, pageCount, opts.reversePages);
        Bitmap8 bm;
        std::vector<ImageRect> imageRects;
        if (!engine->renderPage(i, &bm, &imageRects)) {
            log->log(LogLevel::Error, "pipeline", "mupdf render failed");
            return INK_ERR_RENDER;
        }
        std::vector<PlacedGlyph> glyphs;
        std::vector<PdfLink> links;
        if (opts.embedTextLayer || opts.drawRuling) engine->textLayer(i, &glyphs);
        engine->links(i, &links);
        if (noteMupdfCrossesDivider(glyphs, imageRects, opts, bm.width, bm.height))
            noteOverflowPages.fetch_add(1, std::memory_order_relaxed);
        drawMupdfRuling(&bm, glyphs, opts);
        const int shiftDx = rightLeafShiftPx(opts, out);
        if (shiftDx > 0) {
            shiftBitmapLeftForSpread(bm, shiftDx, &imageRects, opts.preset == "note");
            shiftGlyphsAndLinksLeft(&glyphs, &links, shiftDx);
        }
        FooterStrip fLeft, fRight;
        if (footerReg) {
            const double fp = footerFontPx(opts);
            std::string left, right;
            formatFooterLabels(i + 1, pageCount, &left, &right);
            fLeft = renderFooterStrip(left, fp, false, footerReg, footerFb, false);
            fRight = renderFooterStrip(right, fp, false, footerReg, footerFb, true);
        }
        finishMupdfPage(&bm, imageRects, opts, contrastLut, imageLut, pageBackground,
                        footerReg ? &fLeft : nullptr,
                        footerReg ? &fRight : nullptr,
                        i + 1, pageCount);
        if (pageImages) pageImages->save(out + 1, bm);
        std::vector<uint8_t> jpeg;
        StreamingPdfWriter::ImageCodec codec;
        if (!encodePageImage(bm, imageAreaFraction(imageRects, bm.width, bm.height),
                             opts, &jpeg, &codec)) {
            char emsg[128];
            std::snprintf(emsg, sizeof(emsg),
                          "page encode failed at page %d/%d (likely OOM)",
                          i + 1, pageCount);
            log->log(LogLevel::Error, "pipeline", emsg);
            return INK_ERR_ENCODE;
        }
        mapEpubLinkTargets(&links);
        if (!sink.push(std::move(jpeg), std::move(glyphs), std::move(links), codec)) {
            log->log(LogLevel::Error, "pipeline", "pdf write failed");
            return INK_ERR_WRITE_OUTPUT;
        }
        emit(progressCb, progressUserdata, jobId, INK_STAGE_RENDER,
             100 * (out + 1) / std::max(1, pageCount));
    }
#endif
    if (const int n = noteOverflowPages.load(std::memory_order_relaxed)) {
        char msg[96];
        std::snprintf(msg, sizeof(msg),
                      "note divider crossed by an unbreakable block on %d page(s)", n);
        log->log(LogLevel::Warn, "pipeline", msg);
    }

    if (!sink.finish()) {
        log->log(LogLevel::Error, "pipeline", "pdf write failed");
        return INK_ERR_WRITE_OUTPUT;
    }
    if (opts.embedBookmarks) {
        for (const auto& a : engine->outline()) {
            pdf.addOutline(a.title, a.level,
                           outlinePageIndex(opts, a.pageIndex0, pageCount));
        }
    }

    emit(progressCb, progressUserdata, jobId, INK_STAGE_PACKAGE, 50);
    if (currentJobCancelled()) return INK_ERR_CANCELLED;
    if (!pdf.close()) {
        log->log(LogLevel::Error, "pipeline", "pdf close failed");
        return INK_ERR_WRITE_OUTPUT;
    }
    if (pageImages) pageImages->finish(pdf, opts.splitLandscape ? 2 : 1);
    emit(progressCb, progressUserdata, jobId, INK_STAGE_PACKAGE, 100);
    return INK_OK;
}

}  // namespace docucraft
