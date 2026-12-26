#include "print/pwg.h"
#include <cstdlib>
#include <cstring>
#include <vector>
#include "include/docucraft/api.h"

#include <filesystem>
#include <string>

#include "util/cancel.h"
#include "logger.h"
#include "options.h"
#include "pipeline.h"
#ifdef DOCUCRAFT_HAS_MOBI
#include "parser/ebook_mobi_parser.h"
#endif
#include "render/document_preview.h"
#include "render/sample_preview.h"
#ifdef DOCUCRAFT_HAS_JPEG
#include "encode/jpeg.h"
#endif
#ifdef DOCUCRAFT_HAS_PDFIN
#include "pdf/annotation_exporter.h"
#include "pdf/text_boxes.h"
#endif

namespace {

constexpr const char* kVersion = "0.1.0-m9";

struct CallbackLogger : public docucraft::Logger {
    ink_log_cb cb;
    void* ud;
    CallbackLogger(ink_log_cb c, void* u) : cb(c), ud(u) {}
    void log(docucraft::LogLevel lvl, const char* tag, const char* msg) override {
        if (!cb) return;
        cb((int)lvl, tag, msg, ud);
    }
};

std::filesystem::path pathFromUtf8(const char* s) {
    return s ? std::filesystem::u8path(s) : std::filesystem::path{};
}

}  // namespace

extern "C" {

const char* ink_version(void) {
    return kVersion;
}

ink_status_t ink_convert(const char*      input_path,
                         const char*      output_path,
                         const char*      options_json,
                         const char*      job_id,
                         ink_progress_cb  progress,
                         void*            progress_userdata,
                         ink_log_cb       log,
                         void*            log_userdata) {
    if (!input_path || !output_path || !job_id) return INK_ERR_INVALID_OPTIONS;

    CallbackLogger cbLog(log, log_userdata);

    docucraft::CancelScope job(job_id);
    docucraft::Options opts;
    std::string err;
    if (!docucraft::parseOptions(options_json ? options_json : "", &opts, &err)) {
        cbLog.log(docucraft::LogLevel::Error, "docucraft", err.c_str());
        return INK_ERR_INVALID_OPTIONS;
    }

    return docucraft::runPipeline(pathFromUtf8(input_path),
                                pathFromUtf8(output_path),
                                opts, job_id,
                                progress, progress_userdata,
                                &cbLog);
}


ink_status_t ink_extract(const char*      input_path,
                         const char*      options_json,
                         const char*      out_dir,
                         const char*      job_id,
                         ink_progress_cb  progress,
                         void*            progress_userdata,
                         ink_log_cb       log,
                         void*            log_userdata) {
    if (!input_path || !out_dir || !job_id) return INK_ERR_INVALID_OPTIONS;

    CallbackLogger cbLog(log, log_userdata);

    docucraft::CancelScope job(job_id);
    docucraft::Options opts;
    std::string err;
    if (!docucraft::parseOptions(options_json ? options_json : "", &opts, &err)) {
        cbLog.log(docucraft::LogLevel::Error, "docucraft", err.c_str());
        return INK_ERR_INVALID_OPTIONS;
    }

    return docucraft::runExtract(pathFromUtf8(input_path),
                               pathFromUtf8(out_dir),
                               opts, job_id,
                               progress, progress_userdata,
                               &cbLog);
}


ink_status_t ink_detect_mobi_mode(const char* input_path, const char* job_id, int* out_comic) try {
    if (!input_path || !job_id || !out_comic) return INK_ERR_INVALID_OPTIONS;
#ifdef DOCUCRAFT_HAS_MOBI
    docucraft::CancelScope job(job_id);
    ink_status_t status = INK_OK;
    const bool comic = docucraft::isMobiComicBook(pathFromUtf8(input_path), &status);
    if (docucraft::currentJobCancelled()) return INK_ERR_CANCELLED;
    if (status == INK_OK) *out_comic = comic ? 1 : 0;
    return status;
#else
    return INK_ERR_INVALID_OPTIONS;
#endif
} catch (const std::exception&) {
    return INK_ERR_INTERNAL;
}

void ink_cancel(const char* job_id) {
    if (!job_id) return;
    docucraft::CancelRegistry::instance().cancel(job_id);
}


ink_status_t ink_preview_text(const char* json, const char* locale, int width, int height,
                              uint8_t* gray, size_t stride) {
    return docucraft::renderSample(docucraft::SampleKind::Text, json, locale, 0,
                                  width, height, gray, stride, nullptr);
}

ink_status_t ink_preview_pdf_tone(const char* json, int width, int height,
                                  uint8_t* gray, size_t stride) {
    return docucraft::renderSample(docucraft::SampleKind::PdfTone, json, nullptr, 0,
                                  width, height, gray, stride, nullptr);
}

ink_status_t ink_preview_comic(const char* json, int pageIndex, int width, int height,
                               uint8_t* gray, size_t stride, int* pageCount) {
    return docucraft::renderSample(docucraft::SampleKind::Comic, json, nullptr, pageIndex,
                                  width, height, gray, stride, pageCount);
}

ink_status_t ink_preview_outline(const char* input_path, const char* options_json,
                                 const char* job_id, char** out_json) {
    return docucraft::previewOutline(input_path, options_json, job_id, out_json);
}

ink_status_t ink_preview_page(const char* input_path, const char* options_json, const char* job_id,
                              int unit, int page_index, int width, int height,
                              uint8_t* out_gray, size_t out_stride, int* out_page_count) {
    return docucraft::previewPage(input_path, options_json, job_id, unit, page_index,
                                 width, height, out_gray, out_stride, out_page_count);
}

void ink_preview_release(void) {
    docucraft::PreviewCache::instance().release();
}

ink_status_t ink_export_pdf_annotations(const char* input_path,
                                        const char* output_path,
                                        const char* annotation_packet,
                                        const char* author,
                                        float marker_opacity,
                                        ink_log_cb log,
                                        void* log_userdata) {
    if (!input_path || !output_path || !annotation_packet)
        return INK_ERR_INVALID_OPTIONS;

    CallbackLogger cbLog(log, log_userdata);
#ifdef DOCUCRAFT_HAS_PDFIN
    return docucraft::exportPdfAnnotations(pathFromUtf8(input_path),
                                          pathFromUtf8(output_path),
                                          pathFromUtf8(annotation_packet),
                                          author ? author : "DocuCraft",
                                          marker_opacity,
                                          nullptr,
                                          &cbLog);
#else
    cbLog.log(docucraft::LogLevel::Error, "pdf-annot",
              "PDF input support is disabled");
    return INK_ERR_INVALID_OPTIONS;
#endif
}


ink_status_t ink_export_pdf_annotations_mapped(const char* input_path,
                                                const char* output_path,
                                                const char* annotation_packet,
                                                const char* author,
                                                float marker_opacity,
                                                const int* ink_color_map,
                                                ink_log_cb log,
                                                void* log_userdata) {
    if (!input_path || !output_path || !annotation_packet)
        return INK_ERR_INVALID_OPTIONS;

    CallbackLogger cbLog(log, log_userdata);
#ifdef DOCUCRAFT_HAS_PDFIN
    return docucraft::exportPdfAnnotations(pathFromUtf8(input_path),
                                          pathFromUtf8(output_path),
                                          pathFromUtf8(annotation_packet),
                                          author ? author : "DocuCraft",
                                          marker_opacity,
                                          ink_color_map,
                                          &cbLog);
#else
    cbLog.log(docucraft::LogLevel::Error, "pdf-annot",
              "PDF input support is disabled");
    return INK_ERR_INVALID_OPTIONS;
#endif
}

uint8_t* ink_pwg_encode_rgba(const uint8_t* rgba, size_t stride, int width, int rows,
                             int color, size_t* out_size) {
    if (!rgba || !out_size || width <= 0 || rows <= 0) return nullptr;
    std::vector<uint8_t> packed;
    docucraft::pwg::convertRgba8888(rgba, stride, width, rows, color != 0, &packed);
    std::vector<uint8_t> encoded;
    docucraft::pwg::encodeRows(packed.data(), width, rows, color != 0 ? 3 : 1, &encoded);
    auto* buf = static_cast<uint8_t*>(std::malloc(encoded.empty() ? 1 : encoded.size()));
    if (!buf) return nullptr;
    if (!encoded.empty()) std::memcpy(buf, encoded.data(), encoded.size());
    *out_size = encoded.size();
    return buf;
}

uint8_t* ink_jpeg_encode_rgba_gray(const uint8_t* rgba, size_t stride, int width, int height,
                                   int quality, size_t* out_size) {
    if (!rgba || !out_size || width <= 0 || height <= 0 ||
        stride < static_cast<size_t>(width) * 4) return nullptr;
#ifdef DOCUCRAFT_HAS_JPEG
    docucraft::Bitmap8 gray;
    gray.width = width;
    gray.height = height;
    try {
        gray.pixels.resize(static_cast<size_t>(width) * static_cast<size_t>(height));
    } catch (...) {
        return nullptr;
    }
    for (int y = 0; y < height; ++y) {
        const uint8_t* src = rgba + static_cast<size_t>(y) * stride;
        uint8_t* dst = gray.pixels.data() + static_cast<size_t>(y) * width;
        for (int x = 0; x < width; ++x, src += 4) {
            // Premultiplied RGBA over white: luma(rgb) + (255 - alpha).
            const int luma = (77 * src[0] + 150 * src[1] + 29 * src[2] + 128) >> 8;
            const int v = luma + 255 - src[3];
            dst[x] = static_cast<uint8_t>(v > 255 ? 255 : v);
        }
    }
    std::vector<uint8_t> jpeg;
    if (!docucraft::encodeJpegGray(gray, quality < 1 ? 1 : (quality > 100 ? 100 : quality), &jpeg) ||
        jpeg.empty()) return nullptr;
    auto* buf = static_cast<uint8_t*>(std::malloc(jpeg.size()));
    if (!buf) return nullptr;
    std::memcpy(buf, jpeg.data(), jpeg.size());
    *out_size = jpeg.size();
    return buf;
#else
    (void)quality;
    return nullptr;
#endif
}

float* ink_pdf_text_boxes(const char* pdf_path, int page, int* out_count) {
    if (out_count) *out_count = 0;
    if (!pdf_path || !out_count) return nullptr;
#ifdef DOCUCRAFT_HAS_PDFIN
    const std::vector<float> boxes = docucraft::pdfTextLineBoxes(pdf_path, page);
    if (boxes.empty()) return nullptr;
    auto* buf = static_cast<float*>(std::malloc(boxes.size() * sizeof(float)));
    if (!buf) return nullptr;
    std::memcpy(buf, boxes.data(), boxes.size() * sizeof(float));
    *out_count = static_cast<int>(boxes.size() / 4);
    return buf;
#else
    (void)page;
    return nullptr;
#endif
}

void ink_free(void* ptr) {
    std::free(ptr);
}

}  // extern "C"
