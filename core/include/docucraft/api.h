/**
 * docucraft/api.h — DocuCraft C ABI (platform-agnostic, JNI- and CLI-callable).
 *
 * This is the ONLY header allowed across the language boundary. It contains:
 *   - Status codes (ink_status_t)
 *   - Pipeline stages (ink_stage_t) for progress reporting
 *   - Function pointer typedefs for progress + log callbacks
 *   - Conversion, extraction, sample preview and utility entry points
 *
 * Implementation rules:
 *   1. core/ MUST NOT include <jni.h> or <android/log.h>.
 *   2. File IO uses std::filesystem; no Android AAsset*.
 *   3. Progress is delivered through ink_progress_cb; the Android side wraps
 *      the call site in a JNI trampoline; the desktop CLI side prints to stderr.
 */
#ifndef DOCUCRAFT_API_H_
#define DOCUCRAFT_API_H_

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef enum {
    INK_OK                  = 0,
    INK_ERR_OPEN_INPUT      = 1,
    INK_ERR_PARSE           = 2,
    INK_ERR_LAYOUT          = 3,
    INK_ERR_RENDER          = 4,
    INK_ERR_ENCODE          = 5,
    INK_ERR_WRITE_OUTPUT    = 6,
    INK_ERR_INVALID_OPTIONS = 7,
    INK_ERR_CANCELLED       = 8,
    INK_ERR_DRM_PROTECTED   = 9,
    INK_ERR_INTERNAL        = 99
} ink_status_t;

typedef enum {
    INK_STAGE_PARSE   = 0,
    INK_STAGE_LAYOUT  = 1,
    INK_STAGE_RENDER  = 2,
    INK_STAGE_PACKAGE = 3,
    INK_STAGE_DONE    = 4,
    /* Text recognition of pages without a text layer (pdfOcr); runs before
       the render stage. Numbered after DONE so older frontends keep their
       mapping of 0..4. */
    INK_STAGE_OCR     = 5
} ink_stage_t;

typedef enum {
    INK_LOG_DEBUG = 0,
    INK_LOG_INFO  = 1,
    INK_LOG_WARN  = 2,
    INK_LOG_ERROR = 3
} ink_log_level_t;

/** Progress callback. percent is 0..100 within the given stage. */
typedef void (*ink_progress_cb)(const char* job_id,
                                int          stage,
                                int          percent,
                                void*        userdata);

/** Log callback. tag/msg are NUL-terminated UTF-8. */
typedef void (*ink_log_cb)(int          level,
                           const char*  tag,
                           const char*  msg,
                           void*        userdata);

/**
 * Convert a single document.
 *
 * @param input_path        Absolute path to a supported text, document, or comic input.
 * @param output_path       Absolute path for output PDF or CBZ (will be overwritten).
 * @param options_json      UTF-8 JSON matching docucraft::Options.
 * @param job_id            Caller-chosen identifier; echoed in progress events.
 * @param progress          Optional. NULL silences progress reporting.
 * @param progress_userdata Opaque pointer passed unchanged to progress.
 * @param log               Optional. NULL silences logging.
 * @param log_userdata      Opaque pointer passed unchanged to log.
 *
 * @return INK_OK on success; otherwise an ink_status_t error code.
 */
ink_status_t ink_convert(const char*      input_path,
                         const char*      output_path,
                         const char*      options_json,
                         const char*      job_id,
                         ink_progress_cb  progress,
                         void*            progress_userdata,
                         ink_log_cb       log,
                         void*            log_userdata);

/**
 * Parse a document for translation (bilingual mode) without laying it out.
 * Writes <out_dir>/source.json (blocks with plain text, kind, source page,
 * section; a section list) and the pictures it references as
 * <out_dir>/img_<n>.<ext>. Accepts TXT, MD, EPUB (MuPDF reflow parser) and
 * PDF (text reflow; pdfOcr / OCR cache as in ink_convert). Options use the
 * ink_convert JSON. Progress stages: OCR, PARSE, DONE. Cancel with
 * ink_cancel(job_id).
 */
ink_status_t ink_extract(const char*      input_path,
                         const char*      options_json,
                         const char*      out_dir,
                         const char*      job_id,
                         ink_progress_cb  progress,
                         void*            progress_userdata,
                         ink_log_cb       log,
                         void*            log_userdata);

/** Inspect a PalmDB ebook without producing output. On success, out_comic
 * is 1 for image books and 0 for text. Propagate container and DRM errors. */
ink_status_t ink_detect_mobi_mode(const char* input_path, const char* job_id, int* out_comic);

/** Render built-in samples to caller-owned 8-bit grayscale rows, stride in
 * bytes. Rows are top down, 255 is white. No input document or session is
 * needed. Comic page_index is zero based. A valid out_page_count receives
 * the sheet count even when page_index is out of range. */
ink_status_t ink_preview_text(const char* options_json, const char* locale,
                              int width, int height, uint8_t* out_gray, size_t out_stride);
ink_status_t ink_preview_pdf_tone(const char* options_json,
                                  int width, int height, uint8_t* out_gray, size_t out_stride);
ink_status_t ink_preview_comic(const char* options_json, int page_index,
                               int width, int height, uint8_t* out_gray, size_t out_stride,
                               int* out_page_count);

/** Preview locator outline as UTF-8 JSON, released with ink_free():
 * {"kind":"sections"|"pages","units":[{"title":"…","level":1,"chars":1234}]}.
 * PDF (any pdfMode) and comic inputs list one unit per source page or image.
 * Extracted PDF comic images include their zero-based sourcePage.
 * chars counts the unit's own text in code points, excluding later sections.
 * Uses the preview cache only and never touches the conversion session cache. */
ink_status_t ink_preview_outline(const char* input_path, const char* options_json,
                                 const char* job_id, char** out_json);

/** Lays out one unit with options_json and renders page_index of it to caller-owned
 * 8-bit gray rows (255 white). unit: section index for flow documents (Markdown and bilingual
 * JSON inputs have one unit, 0), source page for PDF, source image for comics.
 * *out_page_count receives the unit's page count. With previewNoteWindow=true,
 * INT_MAX means the note preview has more pages beyond the six-page window.
 * Omit the flag for an exact count. 0 means nothing to show
 * (PDF text without text layer or usable OCR). An out-of-range page_index returns
 * INK_ERR_INVALID_OPTIONS. Cancel with ink_cancel(job_id). Preview cache only. */
ink_status_t ink_preview_page(const char* input_path, const char* options_json, const char* job_id,
                              int unit, int page_index, int width, int height,
                              uint8_t* out_gray, size_t out_stride, int* out_page_count);

/** Drops everything the preview cache holds. Safe to call repeatedly. */
void ink_preview_release(void);

/**
 * Export a PDF copy with Supernote strokes represented as editable PDF Ink
 * annotations. annotation_packet is the compact HCAN v2 stream produced by the
 * Android bridge: centerlines remain editable and native filled contours drive
 * the vector appearance. Page content and pre-existing annotations are kept.
 */
ink_status_t ink_export_pdf_annotations(const char* input_path,
                                        const char* output_path,
                                        const char* annotation_packet,
                                        const char* author,
                                        float       marker_opacity,
                                        ink_log_cb  log,
                                        void*       log_userdata);

/** Same export with optional Supernote three-bucket ink color mapping.
 * ink_color_map[0..2] are black/deep-gray/light-gray targets: 0 original,
 * 1 blue, 2 brown, 3 gray. Pass NULL to keep packet colors. */
ink_status_t ink_export_pdf_annotations_mapped(const char* input_path,
                                                const char* output_path,
                                                const char* annotation_packet,
                                                const char* author,
                                                float       marker_opacity,
                                                const int*  ink_color_map,
                                                ink_log_cb  log,
                                                void*       log_userdata);

/**
 * Text line boxes of PDF page `page` (0-based), visible and invisible text
 * alike (DocuCraft's raster pages keep their words as an invisible layer over
 * the page image). The plugin recolors only these areas of a rendered page.
 * Returns 4 * *out_count floats (left, top, right, bottom per line) as
 * fractions of the page box, origin top-left, to release with ink_free().
 * NULL with *out_count = 0 when the page has no text, on error, or in builds
 * without PDF input support.
 */
float* ink_pdf_text_boxes(const char* pdf_path, int page, int* out_count);

/**
 * PWG Raster line data for the Android direct-print path (print/pwg.h).
 * Converts `rows` rows of RGBA8888 pixels (`stride` bytes per row) to
 * Sgray_8 (color == 0) or Srgb_8 (color != 0) and encodes them as PWG 5102.4
 * line-repeat + PackBits data. Returns a buffer to release with ink_free();
 * *out_size receives its length. NULL on invalid arguments or allocation
 * failure.
 */
uint8_t* ink_pwg_encode_rgba(const uint8_t* rgba,
                             size_t         stride,
                             int            width,
                             int            rows,
                             int            color,
                             size_t*        out_size);

/**
 * Baseline grayscale JPEG of `height` rows of premultiplied RGBA8888 pixels
 * (`stride` bytes per row), composited on white, for the plugin's page
 * thumbnails. Same encoder as the raster PDF pages (baseline, fast DCT).
 * Returns a buffer to release with ink_free(); *out_size receives its
 * length. NULL on invalid arguments, encoder failure, or builds without a
 * JPEG encoder.
 */
uint8_t* ink_jpeg_encode_rgba_gray(const uint8_t* rgba,
                                   size_t         stride,
                                   int            width,
                                   int            height,
                                   int            quality,
                                   size_t*        out_size);

/** Releases a buffer returned by ink_pwg_encode_rgba(),
 *  ink_jpeg_encode_rgba_gray(), ink_pdf_text_boxes() or ink_preview_outline().
 *  NULL is a no-op. */
void ink_free(void* ptr);

/**
 * Ask the ink_convert(), ink_extract() or ink_preview_*() call running with
 * job_id to stop. Safe from any thread. The conversion checks between pages
 * (and between page regions), discards its partial output and returns
 * INK_ERR_CANCELLED. Job ids must be unique per call; a cancel for an id
 * that is not running is kept until a conversion with that id returns.
 */
void ink_cancel(const char* job_id);

/** Returns a static, NUL-terminated semver-ish string. Never NULL. */
const char* ink_version(void);

#ifdef __cplusplus
}  // extern "C"
#endif

#endif  // DOCUCRAFT_API_H_
