#include "pipeline/comic_pipeline.h"
#include "pipeline/pipeline_utils.h"
#include "util/cancel.h"
#if DOCUCRAFT_HAS_PARALLEL
#include "util/thread_pool.h"
#include <deque>
#endif
#include "comic.h"
#include "encode/jpeg.h"
#include "parser/cbz_parser.h"
#include "parser/mobi_parser.h"
#include "parser/pdf_comic_parser.h"
#include "pdf/page_image_dump.h"
#include "pdf/streaming_pdf_writer.h"
#include "util/zip_writer.h"
#include "image/dither.h"
#include "image/image_decoder.h"
#if DOCUCRAFT_HAS_EPUB
#include "parser/epub_parser.h"
#endif

#include <cstring>
#include <memory>
#include <optional>

namespace docucraft {

#if DOCUCRAFT_HAS_COMIC && DOCUCRAFT_HAS_DITHER
// Blank page: under 0.15% of sampled pixels are 64+ levels darker than the
// paper (90th percentile gray). A lone page number is about 0.05%; a page of
// light credits text is above 1%.
bool comicPageIsBlank(const Bitmap8& bm) {
    if (bm.width <= 0 || bm.height <= 0) return false;
    uint32_t hist[256] = {};
    uint32_t n = 0;
    for (int y = 0; y < bm.height; y += 2) {
        const uint8_t* row = bm.pixels.data() + (size_t)y * bm.width;
        for (int x = 0; x < bm.width; x += 2) { ++hist[row[x]]; ++n; }
    }
    if (n == 0) return false;
    uint32_t acc = 0;
    int paper = 255;
    for (int v = 0; v < 256; ++v) {
        acc += hist[v];
        if (acc >= n - n / 10) { paper = v; break; }
    }
    if (paper < 128) return false;   // dark page, not an empty one
    uint32_t ink = 0;
    for (int v = 0; v < paper - 64; ++v) ink += hist[v];
    return ink * 10000ull < n * 15ull;
}

void applyComicTone(Bitmap8* bm, int level) {
    if (!bm || level == 0) return;
    const double g = std::pow(2.0, level / 10.0);
    uint8_t lut[256];
    for (int v = 0; v < 256; ++v)
        lut[v] = (uint8_t)std::lround(255.0 * std::pow(v / 255.0, g));
    for (auto& p : bm->pixels) p = lut[p];
}

// White bands above and below, each percent% of the image height.
void padComicTopBottom(Bitmap8* bm, int percent) {
    if (!bm || percent <= 0 || bm->width <= 0 || bm->height <= 0) return;
    const int pad = (int)std::lround(bm->height * percent / 100.0);
    if (pad <= 0) return;
    Bitmap8 out;
    out.width = bm->width;
    out.height = bm->height + 2 * pad;
    out.pixels.assign((size_t)out.width * out.height, 255);
    std::memcpy(out.pixels.data() + (size_t)pad * out.width, bm->pixels.data(), bm->pixels.size());
    *bm = std::move(out);
}

// Copies src onto dst (white) with its top-left corner at (x, y).
void blitComicPage(const Bitmap8& src, Bitmap8* dst, int x, int y) {
    for (int row = 0; row < src.height; ++row) {
        const int dy = y + row;
        if (dy < 0 || dy >= dst->height) continue;
        std::memcpy(dst->pixels.data() + (size_t)dy * dst->width + x,
                    src.pixels.data() + (size_t)row * src.width, src.width);
    }
}

// Two pages side by side, each centred vertically when heights differ.
Bitmap8 joinComicSpread(const Bitmap8& left, const Bitmap8& right) {
    Bitmap8 out;
    out.width = left.width + right.width;
    out.height = std::max(left.height, right.height);
    out.pixels.assign((size_t)out.width * out.height, 255);
    blitComicPage(left, &out, 0, (out.height - left.height) / 2);
    blitComicPage(right, &out, left.width, (out.height - right.height) / 2);
    return out;
}

// A lone page in spread mode: centred on a white canvas two pages wide.
Bitmap8 centreComicPage(const Bitmap8& page) {
    Bitmap8 out;
    out.width = page.width * 2;
    out.height = page.height;
    out.pixels.assign((size_t)out.width * out.height, 255);
    blitComicPage(page, &out, page.width / 2, 0);
    return out;
}

// Columns [x, x + w) of a page, full height.
Bitmap8 cropComicColumns(const Bitmap8& page, int x, int w) {
    Bitmap8 out;
    out.width = w;
    out.height = page.height;
    out.pixels.resize((size_t)w * page.height);
    for (int row = 0; row < page.height; ++row)
        std::memcpy(out.pixels.data() + (size_t)row * w,
                    page.pixels.data() + (size_t)row * page.width + x, w);
    return out;
}

bool ComicSheets::validOptions(const Options& opts) {
    const int w = opts.comicResizeW, h = opts.comicResizeH;
    if (opts.ditherLevels > 256) return false;
    if (w == 0 && h == 0) return true;
    return w > 0 && h > 0 && w <= 16384 && h <= 16384 &&
           static_cast<int64_t>(w) * h <= 64 * 1024 * 1024;
}

bool ComicSheets::writeSheet(Bitmap8 sheet) {
    if (currentJobCancelled()) return false;
    padComicTopBottom(&sheet, opts.comicMarginPercent);
    if (opts.comicResizeW > 0 && opts.comicResizeH > 0) {
        int tw = opts.comicResizeW, th = opts.comicResizeH;
        // Spreads are landscape: turn a portrait target around.
        if (sheet.width > sheet.height && tw < th) std::swap(tw, th);
        Bitmap8 scaled;
        scaleToFit(sheet, tw, th, &scaled);
        sheet = std::move(scaled);
    }
    if (opts.ditherAlgo == 1)
        ditherBayer(&sheet, opts.ditherLevels);
    else if (opts.ditherAlgo == 2)
        ditherFloydSteinberg(&sheet, opts.ditherLevels);
    return sink_(std::move(sheet));
}

bool ComicSheets::flushPending() {
    if (!havePending) return true;
    havePending = false;
    Bitmap8 lone = centreComicPage(pending);
    pending = {};
    return writeSheet(std::move(lone));
}

bool ComicSheets::placePage(Bitmap8 page) {
    applyComicTone(&page, opts.comicTone);
    const bool splitSpreads = opts.comicSplitSpread && !opts.comicSpread;
    const bool first = placedPages++ == 0;
    if (splitSpreads && page.width > page.height) {
        // Halves in reading order; an odd width gives the extra column
        // to the right half.
        const int leftW = page.width / 2;
        Bitmap8 left = cropComicColumns(page, 0, leftW);
        Bitmap8 right = cropComicColumns(page, leftW, page.width - leftW);
        page = {};
        ++splits;
        const bool rightFirst = opts.comicSplitSpread == 1;
        if (!writeSheet(rightFirst ? std::move(right) : std::move(left))) return false;
        return writeSheet(rightFirst ? std::move(left) : std::move(right));
    }
    if (opts.comicSpread == 0) return writeSheet(std::move(page));
    // The cover, and pages already drawn as a spread, stay alone.
    if (first || page.width > page.height) {
        if (!flushPending()) return false;
        if (page.width > page.height) return writeSheet(std::move(page));
        return writeSheet(centreComicPage(page));
    }
    if (!havePending) {
        pending = std::move(page);
        havePending = true;
        return true;
    }
    havePending = false;
    Bitmap8 sheet = opts.comicSpread == 2 ? joinComicSpread(page, pending)
                                          : joinComicSpread(pending, page);
    pending = {};
    ++spreads;
    return writeSheet(std::move(sheet));
}
#endif

bool isComicExtension(const std::string& ext) {
    return ext == ".cbz" || ext == ".zip";
}

ink_status_t parseComicInput(const std::filesystem::path& in, ComicDocument* doc, Logger* log,
                             bool allowEmpty) {
    std::string ext = lowerExt(in);
    if (isMobiExtension(ext)) return parseMobi(in, doc, log, allowEmpty);
    if (isComicExtension(ext))
        return parseCbz(in, doc, log, allowEmpty) ? INK_OK : INK_ERR_PARSE;
#if DOCUCRAFT_HAS_EPUB
    if (ext == ".epub")
        return parseEpubComic(in, doc, log, allowEmpty) ? INK_OK : INK_ERR_PARSE;
#endif
#if DOCUCRAFT_HAS_PDFIN
    // PDF as a comic source requires the explicit --comic flag (opts.comicMode);
    // it is intentionally absent from isComicExtension() so that a plain .pdf
    // still defaults to the text-reflow pipeline.
    if (ext == ".pdf")
        return parsePdfComic(in, doc, log, allowEmpty) ? INK_OK : INK_ERR_PARSE;
#endif
    if (log) log->log(LogLevel::Error, "pipeline", "unsupported comic format");
    return INK_ERR_PARSE;
}

ink_status_t runComicPipeline(const std::filesystem::path& input,
                         const std::filesystem::path& output,
                         const Options& opts, const char* jobId,
                         ink_progress_cb progressCb, void* progressUserdata,
                         Logger* log, ConvertSession& session) {
#if DOCUCRAFT_HAS_DITHER
    if (!ComicSheets::validOptions(opts)) return INK_ERR_INVALID_OPTIONS;
#endif
    // ── Parse: extract images from input ─────────────────────────────
    emit(progressCb, progressUserdata, jobId, INK_STAGE_PARSE, 0);
    const std::string pKey = session.fileKey + "|" + parseFingerprint(input, opts);
    if (currentJobCancelled()) return INK_ERR_CANCELLED;
    if (session.kind == SessionKind::Comic && session.parseKey == pKey &&
        session.comic && !session.comic->pages.empty()) {
        log->log(LogLevel::Info, "pipeline", "comic parse cache hit");
    } else {
        auto parsed = std::make_shared<ComicDocument>();
        const auto status = parseComicInput(input, parsed.get(), log);
        if (status != INK_OK) {
            log->log(LogLevel::Error, "pipeline", "comic parse failed");
            return status;
        }
        if (currentJobCancelled()) return INK_ERR_CANCELLED;
        session.kind = SessionKind::Comic;
        session.parseKey = pKey;
        session.layoutKey.clear();
        session.comic = std::move(parsed);
#if DOCUCRAFT_HAS_TEXT_MODE
        session.text = {};
        session.layout = {};
#endif
#if DOCUCRAFT_HAS_TEXT_MODE && DOCUCRAFT_HAS_PDFIN
        session.epub.reset();
#endif
    }
    const auto& comic = *session.comic;
    {
        char buf[128];
        std::snprintf(buf, sizeof(buf), "comic: %zu pages", comic.pages.size());
        log->log(LogLevel::Info, "pipeline", buf);
    }
    emit(progressCb, progressUserdata, jobId, INK_STAGE_PARSE, 100);
    if (jobCancelled(jobId)) {
        log->log(LogLevel::Info, "pipeline", "cancelled");
        return INK_ERR_CANCELLED;
    }

    // ── Package: images into a CBZ (ZIP with STORE), or into a PDF when the
    // output path ends in .pdf. A PDF read right to left carries reading-order
    // page labels, which Supernote's reader shows; a CBZ page only has its
    // position.
    emit(progressCb, progressUserdata, jobId, INK_STAGE_PACKAGE, 0);

    const bool pdfOut = lowerExt(output) == ".pdf";
#if !DOCUCRAFT_HAS_DITHER
    if (pdfOut) {
        log->log(LogLevel::Error, "pipeline", "comic PDF output needs the image decoder");
        return INK_ERR_INVALID_OPTIONS;
    }
#endif
    ZipWriter cbz;
    std::optional<StreamingPdfWriter> pdf;
    std::unique_ptr<PageImageDump> pageImages;
    if (pdfOut) {
        pdf.emplace(output, opts.pageWidth, opts.pageHeight, log);
        if (!pdf->open()) {
            log->log(LogLevel::Error, "pipeline", "failed to create output PDF");
            return INK_ERR_WRITE_OUTPUT;
        }
        pdf->setMetadata(comic.title, comic.author);
        pdf->setReversedPageLabels(opts.reversePages);
        // Page images are saved in reading order; reverseLeaves() turns them
        // round together with the PDF at the end.
        Options dumpOpts = opts;
        dumpOpts.reversePages = false;
        dumpOpts.splitLandscape = false;
        pageImages = PageImageDump::create(dumpOpts, output, input, log);
        if (pageImages) pdf->setFileId(pageImages->id());
    } else if (!cbz.open(output)) {
        log->log(LogLevel::Error, "pipeline", "failed to create output CBZ");
        return INK_ERR_WRITE_OUTPUT;
    }

    const int pageCount = (int)comic.pages.size();
    int written = 0;       // images in the CBZ; names follow this count
    int skippedBlank = 0;

    struct PendingEntry {
        const char* ext = ".jpg";
        int sourceIndex = -1;            // >= 0: passthrough from comic.pages[sourceIndex].data
        std::vector<uint8_t> owned;      // non-empty when re-encoded
    };
    std::vector<PendingEntry> reversedEntries;

    auto emitEntry = [&](const char* ext, const uint8_t* data, size_t size,
                         int sourceIndex, std::vector<uint8_t>&& owned) -> bool {
        if (opts.reversePages) {
            PendingEntry entry;
            entry.ext = ext;
            entry.sourceIndex = sourceIndex;
            entry.owned = std::move(owned);
            reversedEntries.push_back(std::move(entry));
            ++written;
            return true;
        }
        char name[32];
        std::snprintf(name, sizeof(name), "%04d%s", written + 1, ext);
        if (!cbz.addEntry(name, data, size)) return false;
        ++written;
        return true;
    };

#if DOCUCRAFT_HAS_DITHER
    // Margins and spreads change the picture itself: the CBZ format has no
    // page layout, readers fit each image to the screen.
    const bool splitSpreads = opts.comicSplitSpread != 0 && opts.comicSpread == 0;
    const bool layoutPages = opts.comicMarginPercent > 0 || opts.comicSpread != 0 || splitSpreads;
    const bool resize = opts.comicResizeW > 0 && opts.comicResizeH > 0;
    // A PDF page is a grey JPEG of known size, so every page is decoded.
    const bool reencode = pdfOut || resize || layoutPages || opts.ditherAlgo > 0 ||
                          opts.comicTone != 0;

    ink_status_t sheetError = INK_ERR_WRITE_OUTPUT;
    struct JpegSheet {
        int width, height;
        std::vector<uint8_t> data;
    };
    auto writeJpeg = [&](JpegSheet sheet) {
        auto& jpeg = sheet.data;
        if (pdf) {
            const int page = pdf->addImagePage(jpeg.data(), jpeg.size(), sheet.width, sheet.height);
            if (page < 0) {
                log->log(LogLevel::Error, "pipeline", "failed to write comic pdf page");
                return false;
            }
            if (pageImages)
                pageImages->saveEncoded(page + 1, jpeg.data(), jpeg.size(), sheet.width, sheet.height);
            ++written;
            return true;
        }
        const uint8_t* ptr = jpeg.data();
        const size_t sz = jpeg.size();
        if (!emitEntry(".jpg", ptr, sz, -1, std::move(jpeg))) {
            log->log(LogLevel::Error, "pipeline", "failed to write processed comic page");
            return false;
        }
        return true;
    };
    ComicSheets sheets(opts, [&](Bitmap8 sheet) {
        JpegSheet encoded{sheet.width, sheet.height, {}};
        if (!encodeJpegGray(sheet, opts.jpegQuality, &encoded.data)) {
            sheetError = INK_ERR_ENCODE;
            log->log(LogLevel::Error, "pipeline", "comic jpeg encode failed");
            return false;
        }
        return writeJpeg(std::move(encoded));
    });

#if DOCUCRAFT_HAS_PARALLEL
    // The owner decides which sheets to keep, pairs spreads and writes in
    // order. Independent pages can finish scaling, dithering and JPEG here.
    struct Processed {
        bool decoded = false, blank = false, ok = true;
        Bitmap8 forSpread;
        std::vector<JpegSheet> encoded;
    };
    auto process = [&](int i) {
        Processed result;
        const auto& raw = comic.pages[i].data;
        Bitmap8 bm;
        if (currentJobCancelled() || !decodeToGrayOnWhite(raw.data(), raw.size(), &bm))
            return result;
        result.decoded = true;
        result.blank = opts.comicSkipBlank && comicPageIsBlank(bm);
        // Only the owner knows whether the last blank must be retained.
        if (result.blank && i + 1 < pageCount) return result;
        if (opts.comicSpread) {
            result.forSpread = std::move(bm);
        } else {
            ComicSheets local(opts, [&](Bitmap8 sheet) {
                result.encoded.push_back({sheet.width, sheet.height, {}});
                return encodeJpegGray(sheet, opts.jpegQuality, &result.encoded.back().data);
            });
            result.ok = local.placePage(std::move(bm));
        }
        return result;
    };
    // Keep large scans from multiplying decoder scratch space across cores.
    int workers = reencode ? std::min(4, renderWorkers(opts, pageCount)) : 1;
    if (workers > 1) {
        int64_t largest = (int64_t)opts.comicResizeW * opts.comicResizeH;
        for (const auto& image : comic.pages) {
            if (currentJobCancelled()) return INK_ERR_CANCELLED;
            int w = 0, h = 0;
            if (imageInfo(image.data.data(), image.data.size(), &w, &h))
                largest = std::max(largest, (int64_t)w * h);
        }
        while (workers > 1 && largest > (16LL << 20) / workers) --workers;
    }
    std::deque<std::future<Processed>> queued;
    std::unique_ptr<ThreadPool> pool;
    if (workers > 1) pool = std::make_unique<ThreadPool>(workers);
    int next = 0;
#endif
#endif

    for (int i = 0; i < pageCount; ++i) {
        if (jobCancelled(jobId)) {
            if (log) log->log(LogLevel::Info, "pipeline", "cancelled");
            return INK_ERR_CANCELLED;
        }
        const auto& d = comic.pages[i].data;

#if DOCUCRAFT_HAS_DITHER
        // Blank checks need the pixels; keep the last page so the output is
        // never empty.
        const bool checkBlank = opts.comicSkipBlank
                             && !(i == pageCount - 1 && written == 0 && !sheets.hasPending());
        // WebP pages are always decoded and written as JPEG: readers (MuPDF)
        // do not count .webp entries of a CBZ as pages.
        const bool webp = isWebpImage(d.data(), d.size());
        if (reencode || checkBlank || webp) {
            // Decode → blank check → tone → (spread, margin, resize, dither) → JPEG
            Bitmap8 bm;
            bool decoded, blank;
#if DOCUCRAFT_HAS_PARALLEL
            Processed result;
            if (pool) {
                while (next < pageCount && (int)queued.size() < workers)
                    queued.push_back(pool->submit(process, next++));
                result = queued.front().get();
                queued.pop_front();
                if (currentJobCancelled()) return INK_ERR_CANCELLED;
                decoded = result.decoded;
                blank = checkBlank && result.blank;
                bm = std::move(result.forSpread);
            } else
#endif
            {
                decoded = decodeToGrayOnWhite(d.data(), d.size(), &bm);
                blank = decoded && checkBlank && comicPageIsBlank(bm);
            }
            if (!decoded) {
                char msg[128];
                std::snprintf(msg, sizeof(msg), "decode failed: %s",
                              comic.pages[i].filename.c_str());
                log->log(LogLevel::Warn, "pipeline", msg);
                // Fall through to write the original; a waiting left page
                // goes out first so the order holds.
                if (!sheets.flushPending()) return sheetError;
            } else if (blank) {
                char msg[160];
                std::snprintf(msg, sizeof(msg), "comic: skipped blank page %d (%s)",
                              i + 1, comic.pages[i].filename.c_str());
                log->log(LogLevel::Info, "pipeline", msg);
                ++skippedBlank;
                emit(progressCb, progressUserdata, jobId, INK_STAGE_PACKAGE,
                     100 * (i + 1) / std::max(1, pageCount));
                continue;
            } else if (reencode || webp) {
#if DOCUCRAFT_HAS_PARALLEL
                if (pool && !opts.comicSpread) {
                    if (!result.ok) return INK_ERR_ENCODE;
                    if (result.encoded.size() == 2) ++sheets.splits;
                    for (auto& sheet : result.encoded)
                        if (!writeJpeg(std::move(sheet))) return sheetError;
                } else
#endif
                if (!sheets.placePage(std::move(bm))) return sheetError;
                emit(progressCb, progressUserdata, jobId, INK_STAGE_PACKAGE,
                     100 * (i + 1) / std::max(1, pageCount));
                continue;
            }
        }
#endif

        if (pdfOut) {
            // Only decoded pages fit in a PDF; the original bytes cannot go in.
            char msg[160];
            std::snprintf(msg, sizeof(msg), "comic: page %d (%s) left out of the PDF",
                          i + 1, comic.pages[i].filename.c_str());
            log->log(LogLevel::Warn, "pipeline", msg);
            emit(progressCb, progressUserdata, jobId, INK_STAGE_PACKAGE,
                 100 * (i + 1) / std::max(1, pageCount));
            continue;
        }

        // No processing (or decode failed): pass through original image data
        const char* ext = ".jpg";
        if (d.size() >= 4 && d[0] == 0x89 && d[1] == 'P')
            ext = ".png";
        else if (d.size() >= 3 && d[0] == 'G' && d[1] == 'I')
            ext = ".gif";
        else if (d.size() >= 2 && d[0] == 'B' && d[1] == 'M')
            ext = ".bmp";
        else if (d.size() >= 12 && d[0] == 'R' && d[1] == 'I' &&
                 d[2] == 'F' && d[3] == 'F' && d[8] == 'W' &&
                 d[9] == 'E' && d[10] == 'B' && d[11] == 'P')
            ext = ".webp";

        if (!emitEntry(ext, d.data(), d.size(), i, {})) {
            char msg[128];
            std::snprintf(msg, sizeof(msg), "failed to write page %d/%d",
                          i + 1, pageCount);
            log->log(LogLevel::Error, "pipeline", msg);
            return INK_ERR_WRITE_OUTPUT;
        }


        emit(progressCb, progressUserdata, jobId, INK_STAGE_PACKAGE,
             100 * (i + 1) / std::max(1, pageCount));
    }
#if DOCUCRAFT_HAS_DITHER
    if (!sheets.flushPending()) return sheetError;
    if (layoutPages) {
        char msg[160];
        std::snprintf(msg, sizeof(msg), "comic layout: margin=%d%% spread=%d split=%d images=%d spreads=%d splits=%d",
                      opts.comicMarginPercent, opts.comicSpread, opts.comicSplitSpread,
                      written, sheets.spreads, sheets.splits);
        log->log(LogLevel::Info, "pipeline", msg);
    }
#endif
    if (skippedBlank > 0) {
        char msg[96];
        std::snprintf(msg, sizeof(msg), "comic: %d page(s) written, %d blank skipped",
                      written, skippedBlank);
        log->log(LogLevel::Info, "pipeline", msg);
    }

    if (pdf) {
        if (pdf->pageCount() == 0) {
            log->log(LogLevel::Error, "pipeline", "comic: no page could be decoded");
            return INK_ERR_PARSE;
        }
        if (opts.reversePages) {
            pdf->reversePageOrder();
            if (pageImages) pageImages->reverseLeaves(pdf->pageCount());
        }
        if (!pdf->close()) {
            log->log(LogLevel::Error, "pipeline", "comic pdf close failed");
            return INK_ERR_WRITE_OUTPUT;
        }
        if (pageImages) pageImages->finish(*pdf, 1);
        return INK_OK;
    }

    if (opts.reversePages) {
        int outNum = 0;
        for (size_t k = reversedEntries.size(); k > 0; --k) {
            if (jobCancelled(jobId)) {
                if (log) log->log(LogLevel::Info, "pipeline", "cancelled");
                return INK_ERR_CANCELLED;
            }
            const auto& entry = reversedEntries[k - 1];
            const uint8_t* data = entry.sourceIndex >= 0
                ? comic.pages[(size_t)entry.sourceIndex].data.data()
                : entry.owned.data();
            const size_t size = entry.sourceIndex >= 0
                ? comic.pages[(size_t)entry.sourceIndex].data.size()
                : entry.owned.size();
            char name[32];
            std::snprintf(name, sizeof(name), "%04d%s", outNum + 1, entry.ext);
            if (!cbz.addEntry(name, data, size)) {
                log->log(LogLevel::Error, "pipeline", "failed to write reversed comic page");
                return INK_ERR_WRITE_OUTPUT;
            }
            ++outNum;
        }
        static const char kReverseMeta[] = "{\"reversePages\":true}\n";
        if (!cbz.addEntry("docucraft.json",
                          reinterpret_cast<const uint8_t*>(kReverseMeta),
                          sizeof(kReverseMeta) - 1)) {
            log->log(LogLevel::Error, "pipeline", "failed to write comic metadata");
            return INK_ERR_WRITE_OUTPUT;
        }
    }

    if (!cbz.close()) {
        log->log(LogLevel::Error, "pipeline", "cbz close failed");
        return INK_ERR_WRITE_OUTPUT;
    }
    return INK_OK;
}

}  // namespace docucraft
