#ifndef DOCUCRAFT_LAYOUT_EPUB_MUPDF_H_
#define DOCUCRAFT_LAYOUT_EPUB_MUPDF_H_

#include <filesystem>
#include <memory>
#include <string>
#include <vector>

#include "../layout/line_box.h"        // PlacedGlyph, HeadingAnchor
#include "../logger.h"
#include "../options.h"
#include "../render/page_raster.h"     // Bitmap8
#include "../render/contrast_lut.h"    // ImageRect
#include "../pdf/streaming_pdf_writer.h"

namespace docucraft {

// EPUB layout engine backed by MuPDF's built-in HTML/EPUB layout
// (fz_open_document + fz_layout_document). Gives full CSS, tables, inline
// images and pagination for free, but HORIZONTAL layout only — MuPDF 1.24
// has no writing-mode: vertical-rl support, so vertical EPUB stays on the
// home-grown VerticalLayout.
//
// Coordinate contract (same as the rest of the pipeline): 1 CSS px = 1
// output bitmap px = 1 PDF pt. The book is laid out into the content area
// (page minus margins); renderPage/textLayer coordinates are in full-page
// pixel space with margins already applied.
class MupdfEpubEngine {
public:
    MupdfEpubEngine();
    ~MupdfEpubEngine();

    // Opens the EPUB and lays it out (parse + layout in one step).
    // Returns false (with a log message) on any MuPDF error — callers are
    // expected to fall back to the legacy parser.
    // A non-empty spinePath (in-archive path of a spine document) lays out
    // that document alone: pages are its pages, and the outline and link
    // targets stay empty (previews of one chapter).
    bool open(const std::filesystem::path& epubPath, const Options& opts,
              Logger* log, const std::string& spinePath = {});
    void close();
    void setLogger(Logger* log);

    int pageCount() const;

    // The MuPDF context links each font hook to its owning engine.
    void* hookSystemFont(void* ctx, int bold);
    void* hookCjkFont(void* ctx);
    void* hookFallbackFont(void* ctx, int script, int bold);

    // Rasterizes a page into a full-page grayscale bitmap (white background).
    // This serial convenience method uses the engine context directly. When
    // imageRects is non-null it is filled with the page's raster-image
    // rectangles (full-page pixel coords) so callers can give pictures an
    // independent contrast curve.
    bool renderPage(int pageIndex0, Bitmap8* out,
                    std::vector<ImageRect>* imageRects = nullptr);

    // Page-sized background from Options.backgroundPath, or nullptr. Pages are
    // rendered on white; callers add it with compositePageBackground.
    const Bitmap8* pageBackground() const;

    // MuPDF documents are read through the main context only. Each page is
    // first recorded into a display list there, then replayed by a worker using
    // an independent fz_clone_context. This is MuPDF's required multi-threaded
    // rendering model for reflowable EPUB/HTML documents.
    class PageDisplayList {
    public:
        ~PageDisplayList();
        bool isReady() const { return list_ != nullptr; }

    private:
        friend class MupdfEpubEngine;
        friend class PageRenderer;
        explicit PageDisplayList(MupdfEpubEngine* engine);
        MupdfEpubEngine* engine_ = nullptr;
        void* list_ = nullptr;
    };

    class PageRenderer {
    public:
        ~PageRenderer();
        bool isReady() const { return ctx_ != nullptr; }
        bool renderPage(const PageDisplayList& page, Bitmap8* out,
                        std::vector<ImageRect>* imageRects = nullptr,
                        std::vector<PlacedGlyph>* glyphs = nullptr);

    private:
        friend class MupdfEpubEngine;
        explicit PageRenderer(MupdfEpubEngine* engine);
        MupdfEpubEngine* engine_ = nullptr;
        void* ctx_ = nullptr;
    };

    std::shared_ptr<PageDisplayList> preparePage(int pageIndex0);
    std::unique_ptr<PageRenderer> createPageRenderer();

    // Per-character text layer in full-page pixel coordinates. Only
    // x/y/fontPx/sourceUtf8 of PlacedGlyph are meaningful (glyphIndex=0),
    // which is all StreamingPdfWriter needs.
    void textLayer(int pageIndex0, std::vector<PlacedGlyph>* out);

    // Link rectangles are returned in full output-page coordinates.
    void links(int pageIndex0, std::vector<PdfLink>* out);

    const std::vector<HeadingAnchor>& outline() const;

    std::string title;
    std::string author;

private:
    bool renderPageInContext(void* ctx, int pageIndex0, Bitmap8* out,
                             std::vector<ImageRect>* imageRects);
    void textLayerInContext(void* ctx, int pageIndex0,
                            std::vector<PlacedGlyph>* out);
    void glyphsFromStextPage(void* stextPage, std::vector<PlacedGlyph>* out);
    // Fills `out` with FZ_STEXT_BLOCK_IMAGE bboxes (margin-offset, full-page
    // pixel coords). Either page-number or display-list source may be used.
    void imageRectsFromStextPage(void* ctx, void* stextPage,
                                 std::vector<ImageRect>* out);

    struct Impl;
    std::unique_ptr<Impl> impl_;
};

}  // namespace docucraft

#endif  // DOCUCRAFT_LAYOUT_EPUB_MUPDF_H_
