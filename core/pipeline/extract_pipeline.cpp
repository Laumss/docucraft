#include "pipeline/extract_pipeline.h"
#include "pipeline/text_pipeline.h"
#include "parser/pdf_parser.h"
#if DOCUCRAFT_HAS_EPUB
#include "parser/epub_parser.h"
#include "util/zip_reader.h"
#endif
#include "parser/text_normalizer.h"
#include "source_export.h"
#include "pipeline/pipeline_utils.h"
#include "util/cancel.h"

namespace docucraft {

#if DOCUCRAFT_HAS_EPUB && DOCUCRAFT_HAS_TEXT_MODE
// Resolve anchors with exactly the same block mapping as the full translation.
// A preview covers the chapter's own text, stopping before its first child.
static bool selectEpubChapter(const std::filesystem::path& input, Document& doc,
                              const EpubPreview& preview) {
    const auto sections = buildSourceSections(doc, 0);
    int first = -1, end = (int)doc.blocks.size();
    for (const auto& section : sections) {
        if (first >= 0) {
            if (section.firstBlock > first) {
                end = section.firstBlock;
                break;
            }
        } else if (section.tocIndex >= 0 ? doc.epubTarget(section.tocIndex) == preview.chapter
                                         : preview.chapter == "front" && section.firstBlock == 0) {
            first = section.firstBlock;
        }
    }
    if (first < 0 || currentJobCancelled()) return false;
    // The spine boundary may add a page break to the previous section. A standalone
    // chapter must not start or end with a blank page.
    while (end > first && doc.blocks[end - 1].kind == BlockKind::PageBreak) --end;
    while (first < end && doc.blocks[first].kind == BlockKind::PageBreak) ++first;
    doc.blocks.resize(end);
    doc.blocks.erase(doc.blocks.begin(), doc.blocks.begin() + first);
    doc.epubToc.clear();
    // Resolve only images in the retained range, even for chapters sharing one XHTML.
    ZipReader zip;
    bool opened = false;
    for (const auto& block : doc.blocks) {
        if (currentJobCancelled()) return false;
        if (block.kind != BlockKind::Image || block.imageIndex < 0) continue;
        const auto i = (size_t)block.imageIndex;
        if (i >= preview.imagePaths.size() || i >= doc.images.size()) continue;
        if (!opened) {
            if (!zip.open(input)) return false;
            zip.entries();
            opened = true;
        }
        zip.read(preview.imagePaths[i], &doc.images[i].rawBytes);
    }
    return true;
}
#endif

ink_status_t extractSource(const std::filesystem::path& input,
                        const std::filesystem::path& outDir,
                        const Options& opts,
                        const char* jobId,
                        ink_progress_cb progressCb,
                        void* progressUserdata,
                        Logger* log) {
#if DOCUCRAFT_HAS_TEXT_MODE
    const std::string ext = lowerExt(input);
    std::string format;
    if (ext == ".txt") format = "txt";
    else if (ext == ".md" || ext == ".markdown") format = "md";
#if DOCUCRAFT_HAS_MOBI
    else if (isMobiExtension(ext)) format = ext.substr(1);
#endif
#if DOCUCRAFT_HAS_DOCX
    else if (ext == ".docx") format = "docx";
#endif
#if DOCUCRAFT_HAS_PDFIN
    else if (ext == ".epub") format = "epub";
    else if (ext == ".pdf") format = "pdf";
#endif
    if (format.empty()) {
        log->log(LogLevel::Error, "extract", "unsupported input extension");
        return INK_ERR_INVALID_OPTIONS;
    }
    // The translation keeps the source script; zh conversion is for display.
    Options eo = opts;
    eo.zhConvert = ZhConvert::None;
    eo.pdfMode = PdfMode::Reflow;

    Document doc;
    bool pageBased = format == "pdf";
    ink_status_t status = INK_ERR_PARSE;
#if DOCUCRAFT_HAS_PDFIN
    PdfOcrText pdfOcrText;
    std::string ocrKey;
    if (!loadPdfOcrForParse(input, eo, jobId, progressCb, progressUserdata, log, &pdfOcrText, &ocrKey))
        return INK_ERR_CANCELLED;
    emit(progressCb, progressUserdata, jobId, INK_STAGE_PARSE, 0);
    if (format == "epub") {
        // Keep the original equations, hyperlinks and chapter anchors.
        // Page extraction is a fallback for books without usable XHTML.
#if DOCUCRAFT_HAS_EPUB
        if (eo.epubIndexOnly || !eo.epubPreviewChapter.empty()) {
            EpubPreview preview;
            preview.indexOnly = eo.epubIndexOnly;
            preview.chapter = eo.epubPreviewChapter;
            status = parseInput(input, &doc, eo, log, &pdfOcrText, &preview);
            if (status != INK_OK) return status;
            if (!preview.indexOnly && !selectEpubChapter(input, doc, preview))
                return currentJobCancelled() ? INK_ERR_CANCELLED : INK_ERR_PARSE;
        } else {
            status = parseInput(input, &doc, eo, log, &pdfOcrText);
        }
#endif
        if (status != INK_OK && !currentJobCancelled()) {
            doc = Document{};
            if (parsePdf(input, &doc, log)) {
                pageBased = true;
                normalizeSourceParagraphIndents(&doc);
                status = INK_OK;
            }
        }
    } else {
        status = parseInput(input, &doc, eo, log, &pdfOcrText);
    }
#else
    emit(progressCb, progressUserdata, jobId, INK_STAGE_PARSE, 0);
    status = parseInput(input, &doc, eo, log, nullptr);
#endif
    if (jobCancelled(jobId)) {
        log->log(LogLevel::Info, "extract", "cancelled");
        return INK_ERR_CANCELLED;
    }
    if (status != INK_OK) {
        log->log(LogLevel::Error, "extract", "parse failed");
        return status;
    }
    emit(progressCb, progressUserdata, jobId, INK_STAGE_PARSE, 100);
    if (currentJobCancelled()) return INK_ERR_CANCELLED;
    if (pageBased) joinSplitParagraphs(&doc);
    if (!writeSourceExport(doc, format, outDir, log, format == "epub" && eo.epubIndexOnly,
                           format == "epub" && !eo.epubPreviewChapter.empty())) return INK_ERR_WRITE_OUTPUT;
    return INK_OK;
#else
    (void)input; (void)outDir; (void)opts; (void)jobId; (void)progressCb; (void)progressUserdata;
    log->log(LogLevel::Error, "extract", "text conversion disabled (DOCUCRAFT_TEXT_MODE=OFF)");
    return INK_ERR_INVALID_OPTIONS;
#endif
}

}  // namespace docucraft
