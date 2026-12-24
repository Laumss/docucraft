#include "pipeline/extract_pipeline.h"
#include "pipeline/text_pipeline.h"
#include "parser/pdf_parser.h"
#include "parser/text_normalizer.h"
#include "source_export.h"
#include "pipeline/pipeline_utils.h"
#include "util/cancel.h"

namespace docucraft {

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
#if DOCUCRAFT_HAS_EPUB
        status = parseInput(input, &doc, eo, log, &pdfOcrText);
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
    if (!writeSourceExport(doc, format, outDir, log)) return INK_ERR_WRITE_OUTPUT;
    return INK_OK;
#else
    (void)input; (void)outDir; (void)opts; (void)jobId; (void)progressCb; (void)progressUserdata;
    log->log(LogLevel::Error, "extract", "text conversion disabled (DOCUCRAFT_TEXT_MODE=OFF)");
    return INK_ERR_INVALID_OPTIONS;
#endif
}

}
