#pragma once

#include "pipeline.h"
#include "document.h"
#include "layout/horizontal_layout.h"
#include "render/page_raster.h"
#include "pdf/streaming_pdf_writer.h"
#include "render/contrast_lut.h"

namespace docucraft {

std::string lowerExt(const std::filesystem::path& p);
inline bool isMobiExtension(const std::string& ext) {
    return ext == ".mobi" || ext == ".prc" || ext == ".azw3" || ext == ".kf8";
}
bool isBilingualJson(const std::filesystem::path& p);
void emit(ink_progress_cb cb, void* ud, const char* job, ink_stage_t s, int pct);
int renderWorkers(const Options& opts, int pageCount);

#if DOCUCRAFT_HAS_TEXT_MODE
int pdfSheetWidth(const Options& o);
int outlinePageIndex(const Options& o, int leafIndex0, int pageCount);
std::vector<HeadingAnchor> epubOutlineForLayout(const Document& doc,
                                                const LayoutResult& layout);
std::vector<HeadingAnchor> pdfOutlineForLayout(const Document& doc, const LayoutResult& layout);
std::vector<PdfLink> legacyLinksForPage(const Document& doc,
                                        const LayoutResult& layout,
                                        int pageIndex0, bool vertical);
int rightLeafShiftPx(const Options& o, int outLeafIdx0);
void shiftGlyphsAndLinksLeft(std::vector<PlacedGlyph>* glyphs,
                             std::vector<PdfLink>* links, int dx);
void applyBookSpread(Options* o, Logger* log);
// One book-spread sheet for previews: `left` and `right` leaves (either may
// be null) side by side with a signed gap, the right leaf moved
// left by rightLeafShiftPx as the conversion does. `o` is the spread-applied
// options. Raster PDFs already position their right leaf during rendering.
Bitmap8 joinSpreadLeaves(const Bitmap8* left, Bitmap8* right, const Options& o,
                         bool raster = false);
uint64_t threadCpuMs();
std::string cpuProbe();
double imageAreaFraction(const PageGlyphs& page, int pageW, int pageH);
double imageAreaFraction(const std::vector<ImageRect>& rects, int pageW, int pageH);
bool encodePageImage(const Bitmap8& bm, double imageAreaFrac, const Options& o,
                     std::vector<uint8_t>* out,
                     StreamingPdfWriter::ImageCodec* codec);
struct SpreadSink {
    StreamingPdfWriter& pdf;
    bool split = false;
    bool embedText = false;
    int leafW = 0;
    int leafH = 0;
    int rightX = 0;
    bool leftOnTop = false;
    using Codec = StreamingPdfWriter::ImageCodec;
    std::vector<uint8_t> pendingJpeg;
    std::vector<PlacedGlyph> pendingGlyphs;
    std::vector<PdfLink> pendingLinks;
    Codec pendingCodec = Codec::Jpeg;
    bool havePending = false;

    bool emit(const std::vector<uint8_t>& leftJpeg,
              const std::vector<PlacedGlyph>& leftGlyphs,
              const std::vector<PdfLink>& leftLinks,
              const std::vector<uint8_t>* rightJpeg,
              const std::vector<PlacedGlyph>* rightGlyphs,
              const std::vector<PdfLink>* rightLinks,
              Codec leftCodec, Codec rightCodec) {
        std::vector<PlacedGlyph> glyphs;
        if (embedText) {
            glyphs = leftGlyphs;
            if (rightGlyphs) {
                glyphs.reserve(glyphs.size() + rightGlyphs->size());
                for (auto g : *rightGlyphs) {
                    g.x += (float)rightX;
                    if (g.hasTextOrigin) g.textX += (float)rightX;
                    glyphs.push_back(std::move(g));
                }
            }
        }
        const uint8_t* right = (rightJpeg && !rightJpeg->empty()) ? rightJpeg->data() : nullptr;
        const size_t rightSize = right ? rightJpeg->size() : 0;
        std::vector<PdfLink> links = leftLinks;
        if (rightLinks) {
            links.reserve(links.size() + rightLinks->size());
            for (auto link : *rightLinks) {
                link.x0 += static_cast<float>(rightX);
                link.x1 += static_cast<float>(rightX);
                links.push_back(std::move(link));
            }
        }
        return pdf.addJpegSpread(leftJpeg.data(), leftJpeg.size(),
                                 right, rightSize, leafW, leafH, glyphs, links,
                                 leftCodec, rightCodec, rightX, leftOnTop) >= 0;
    }

    bool push(std::vector<uint8_t> jpeg, std::vector<PlacedGlyph> glyphs = {},
              std::vector<PdfLink> links = {}, Codec codec = Codec::Jpeg) {
        if (jpeg.empty()) return false;
        if (!split) {
            if (embedText)
                return pdf.addJpegPage(jpeg.data(), jpeg.size(), glyphs, links, codec) >= 0;
            return pdf.addJpegPage(jpeg.data(), jpeg.size(), {}, links, codec) >= 0;
        }
        if (!havePending) {
            pendingJpeg = std::move(jpeg);
            pendingGlyphs = std::move(glyphs);
            pendingLinks = std::move(links);
            pendingCodec = codec;
            havePending = true;
            return true;
        }
        const bool ok = emit(pendingJpeg, pendingGlyphs, pendingLinks, &jpeg, &glyphs, &links,
                             pendingCodec, codec);
        havePending = false;
        pendingJpeg.clear();
        pendingGlyphs.clear();
        pendingLinks.clear();
        return ok;
    }

    bool finish() {
        if (!split || !havePending) return true;
        const bool ok = emit(pendingJpeg, pendingGlyphs, pendingLinks, nullptr, nullptr, nullptr,
                             pendingCodec, pendingCodec);
        havePending = false;
        pendingJpeg.clear();
        pendingGlyphs.clear();
        pendingLinks.clear();
        return ok;
    }
};
SpreadSink makeSpreadSink(StreamingPdfWriter& pdf, const Options& o);
#endif

}  // namespace docucraft
