#ifndef DOCUCRAFT_PDF_STREAMING_PDF_WRITER_H_
#define DOCUCRAFT_PDF_STREAMING_PDF_WRITER_H_

#include <cstdint>
#include <cstdio>
#include <filesystem>
#include <utility>
#include <string>
#include <unordered_map>
#include <vector>

#include "../layout/line_box.h"

namespace docucraft {

class Logger;

struct PdfLink {
    float x0 = 0.0f;
    float y0 = 0.0f;
    float x1 = 0.0f;
    float y1 = 0.0f;
    int targetPage0 = -1;
    std::string uri;
    // Destination point on the source page (page space), for writers that
    // map one source page onto several output pages. Not written to the PDF.
    bool hasTargetPoint = false;
    float targetX = 0.0f;   // may be NaN: no horizontal position
    float targetY = 0.0f;
};

// Streaming PDF writer for image pages with bookmarks and invisible text layer.
//
// Flushes each page's data to disk immediately, keeping only a per-object
// byte-offset table and the text-layer CID table in RAM. For a 5000-page book
// the extra memory remains around 1-2 MB for large documents.
//
// PDF 1.4 format. Pages use DCTDecode for JPEG images. Pages passed with
// glyphs carry an invisible CID text layer (render mode 3) for
// OCR/search/selection. No font file is needed: each distinct
// (codepoint, advance width) pair gets its own CID, so the /W array reproduces
// the real advance of every glyph and the ToUnicode CMap maps it back. The
// Type0/CIDFontType2 objects are written at close() time.
class StreamingPdfWriter {
public:
    StreamingPdfWriter(const std::filesystem::path& outPath,
                       int pageWidthPx, int pageHeightPx,
                       Logger* log = nullptr);
    ~StreamingPdfWriter();

    StreamingPdfWriter(const StreamingPdfWriter&) = delete;
    StreamingPdfWriter& operator=(const StreamingPdfWriter&) = delete;

    bool open();

    void setMetadata(const std::string& title, const std::string& author);

    // File identifier written as the trailer /ID (both entries), hex digits
    // only (an even count). Empty: no /ID. Set any time before close().
    void setFileId(const std::string& hex) { fileIdHex_ = hex; }

    // Pages are written last-to-first (Options::reversePages). close() then
    // labels every page with its reading-order number in /PageLabels: the
    // first physical page gets the page count, the last one 1. Supernote's
    // document reader shows a label as "label (n / total)".
    void setReversedPageLabels(bool on) { reversedLabels_ = on; }

    // Page image encoding. Jpeg = DCTDecode 8-bit grey; FlateGray4 =
    // FlateDecode, 4 bits per sample (see encode/flate.h).
    enum class ImageCodec { Jpeg, FlateGray4 };

    // Add an encoded page image, optionally with per-glyph invisible text.
    // Each PlacedGlyph supplies x/y (baseline origin, pixels from top-left),
    // fontPx, advance (pixels; zero is valid, negative falls back to one em),
    // sourceUtf8 and rotated (vertical layout: glyph turned 90° clockwise
    // about x/y).
    int addJpegPage(const uint8_t* jpegData, std::size_t jpegSize,
                    const std::vector<PlacedGlyph>& glyphs = {},
                    const std::vector<PdfLink>& links = {},
                    ImageCodec codec = ImageCodec::Jpeg);

    // rightW >= 0 sets the MediaBox from the actual leaf widths (0 for
    // a single final leaf). The default keeps the text pipeline's fixed sheet.
    int addJpegSpread(const uint8_t* leftJpeg, std::size_t leftSize,
                      const uint8_t* rightJpeg, std::size_t rightSize,
                      int leafW, int leafH,
                      const std::vector<PlacedGlyph>& glyphs = {},
                      const std::vector<PdfLink>& links = {},
                      ImageCodec leftCodec = ImageCodec::Jpeg,
                      ImageCodec rightCodec = ImageCodec::Jpeg,
                      int rightX = -1, bool leftOnTop = false, int rightW = -1);

    // A grey JPEG on a page of its own size: image and MediaBox are
    // widthPx × heightPx (comic pages differ in size). No text layer.
    int addImagePage(const uint8_t* jpegData, std::size_t jpegSize,
                     int widthPx, int heightPx);

    // Reverses the order of the pages added so far, for a writer that learns
    // the page count only at the end (comics read right to left). Bookmarks
    // and link targets keep the old numbering, so add none.
    void reversePageOrder();

    // Attach links after the target page mapping is known.
    bool addLinks(int pageIndex0, const std::vector<PdfLink>& links);

    bool addOutline(const std::string& title, int level, int pageIndex0);

    bool close();

    int pageCount() const { return (int)pageObjIds_.size(); }

    struct OutlineEntry {
        std::string title;
        int         level;
        int         pageIndex0;
    };
    // Bookmarks added so far, in addOutline order (PageImageDump copies them
    // into manifest.json).
    const std::vector<OutlineEntry>& outline() const { return outlines_; }

private:
    struct PageRecord {
        int pageId = 0;
        int imageLeftId = 0;
        int imageRightId = 0;
        int contentId = 0;
        bool spread = false;
        bool hasText = false;
        std::vector<PdfLink> links;
        int width = 0;    // MediaBox; 0 = the writer's page size
        int height = 0;
    };

    int  allocObjId_();
    void beginObject_(int id);
    void endObject_();

    void writeBytes_(const void* data, std::size_t n);
    void writeStr_(const char* s);
    void writeStr_(const std::string& s) { writeStr_(s.c_str()); }
    void writeFmt_(const char* fmt, ...);

    // Append the invisible-text portion of a page content stream to `out`.
    // Returns false when no glyph produced text.
    bool appendTextContent_(const std::vector<PlacedGlyph>& glyphs,
                            std::string& out);
    // CID for a codepoint drawn with the given advance (1/1000 em units).
    uint16_t cidFor_(uint32_t codepoint, int widthUnits);

    std::filesystem::path  outPath_;
    std::filesystem::path  tempPath_;
    int                    pageW_;
    int                    pageH_;
    Logger*                log_;

    std::FILE*             fp_ = nullptr;
    bool                   writeFailed_ = false;
    uint64_t               cursor_ = 0;
    int                    nextId_ = 1;

    std::vector<uint64_t>  offsets_;

    int                    catalogId_ = 0;
    int                    pagesTreeId_ = 0;
    int                    outlinesId_ = 0;
    int                    infoId_ = 0;

    std::vector<int>           pageObjIds_;
    std::vector<PageRecord>    pageRecords_;
    std::vector<OutlineEntry>  outlines_;

    std::string  metaTitle_;
    std::string  metaAuthor_;
    std::string  fileIdHex_;
    bool         reversedLabels_ = false;

    // ── Text layer state ────────────────────────────────────────────────
    // Object IDs for font structures (allocated at first text page, written at close)
    int fontDescObjId_   = 0;
    int cidFontObjId_    = 0;
    int toUnicodeObjId_  = 0;
    int type0FontObjId_  = 0;

    struct TextCid {
        uint32_t codepoint;
        uint16_t width;   // 1/1000 em
    };
    // (codepoint << 16 | width) → CID. CIDs start at 1; index cid-1 in cids_.
    std::unordered_map<uint64_t, uint16_t> cidByKey_;
    std::vector<TextCid> cids_;
    // Codepoint → first CID assigned, used once the CID space is exhausted.
    std::unordered_map<uint32_t, uint16_t> cidByCodepoint_;
    bool cidSpaceFullWarned_ = false;

    std::string textScratch_;   // reused per page
};

}  // namespace docucraft

#endif  // DOCUCRAFT_PDF_STREAMING_PDF_WRITER_H_
