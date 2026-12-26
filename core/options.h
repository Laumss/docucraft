#ifndef DOCUCRAFT_OPTIONS_H_
#define DOCUCRAFT_OPTIONS_H_

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <string>
#include <vector>

namespace docucraft {

enum class Orientation {
    HorizontalLtr,
    VerticalRtl,
};

// EPUB text-layout engine selection. MuPDF (full CSS/tables/inline images)
// only supports horizontal layout; vertical always uses the legacy engine.
enum class EpubEngine {
    Auto = 0,   // MuPDF when available && horizontal, else legacy
    Mupdf,      // force MuPDF (falls back to legacy on failure / vertical)
    Legacy,     // force the home-grown parser + layout
};

// PDF input mode.
enum class PdfMode {
    Reflow = 0,   // extract text, reflow through layout engine
    Raster,       // render each page as-is to bitmap (preserves layout)
};

// Page image codec for the text pipelines (EPUB/TXT/MD). PDF raster and
// comics always write JPEG.
enum class PageCodec {
    Auto = 0,   // 4-bit Flate for pages without pictures, JPEG otherwise
    Jpeg,       // always JPEG at jpegQuality
    Flate,      // always 4-bit Flate (pictures get 16 grey levels, no dither)
};

// Character-level Simplified/Traditional Chinese conversion applied after parse (legacy text path).
// Horizontal EPUB with a non-None mode skips MuPDF so the converted text is used.
enum class ZhConvert {
    None = 0,
    S2T,   // Simplified → Traditional
    T2S,   // Traditional → Simplified
};

struct NoteRegion {
    bool stacked = true; // horizontal divider
    bool before = false; // notes above or left of document
    int divider = 0;

    bool crosses(float start, float end) const {
        return before ? start < divider : end > divider;
    }
};

struct Options {
    std::string fontPath;
    std::string fontPathBold;
    std::string fontPathItalic;     // real Italic face for <em>/<i>; empty → synthetic oblique
    std::string fontPathMono;
    std::string fontPathSans;       // Sans-serif font. Fall back to bold, then regular.
    std::string fontPathKai;        // Kai or Fangsong font. Fall back to regular.

    // Internal/platform-provided system font. Not a user typography slot;
    // layout consults it only after main → sans → kai all miss a glyph.
    std::string fontPathFallback;

    std::vector<uint8_t> fontData;      // if non-empty, used instead of fontPath
    std::vector<uint8_t> fontDataBold;
    std::vector<uint8_t> fontDataItalic;
    std::vector<uint8_t> fontDataMono;
    std::vector<uint8_t> fontDataSans;
    std::vector<uint8_t> fontDataKai;
    std::vector<uint8_t> fontDataFallback;  // platform system font bytes

    int pageWidth    = 1920;
    int pageHeight   = 2560;
    // Concrete raster pixels after the u -> px conversion at parse/CLI entry.
    int marginTop    = 120;
    int marginRight  = 134;
    int marginBottom = 120;
    int marginLeft   = 134;

    double fontSize       = 22.0;        // pixels on the output bitmap
    double lineHeightMul  = 1.6;
    // Heading size as a multiplier of fontSize (h1..h6).
    double headingScale[6] = {2.0, 1.7, 1.45, 1.25, 1.1, 1.0};
    double paragraphSpacing = 6.0;
    double firstLineIndentChars = 0.0;   // paragraph first-line indent, in em (0 = off)

    Orientation orientation = Orientation::HorizontalLtr;
    // Book spread: each leaf is a whole portrait page, two leaves side by side
    // on one sheet. Raster PDF leaves fit the height and have independent widths.
    bool        splitLandscape = false;
    int spreadGap = 0; // signed percent of one leaf width
    bool spreadLeftOnTop = false;
    int spreadOffset() const { return pageWidth + (int)std::lround(pageWidth * (spreadGap / 100.0)); }

    // Use the narrower content width so overlap never hides a whole leaf.
    int rasterRightX(int leftW, int rightW) const {
        const int reference = std::max(0, std::min(leftW, rightW) - marginLeft);
        return leftW + (int)std::lround(reference * (spreadGap / 100.0));
    }

    std::string noteSide = "auto";
    int notePercent = 42;
    int noteGap = 0; // percent of the split dimension
    NoteRegion noteRegion() const {
        const bool stacked = noteSide == "top" || noteSide == "bottom" ||
            (noteSide != "left" && noteSide != "right" && pageHeight >= pageWidth);
        const bool before = noteSide == "top" || noteSide == "left";
        const int extent = stacked ? pageHeight : pageWidth;
        const int pos = (int)std::lround((double)extent * (before ? notePercent : 100 - notePercent) / 100.0);
        return {stacked, before, extent <= 1 ? 0 : std::clamp(pos, 1, extent - 1)};
    }
    bool        reversePages   = false;     // emit pages last-to-first (RTL turn)
    // Bilingual side-by-side layout (.bilingual.json input): source text in
    // the left column, translation in the right, paired blocks start on the
    // same line. Forces horizontal layout; splitLandscape is ignored.
    bool        bilingual      = false;
    // Bilingual layout (JSON "bilingualLayout"): "stacked" = each translation
    // block follows its source block at full width (the usual case);
    // "columns" = source in the left column, translation in the right.
    std::string bilingualLayout = "stacked";
    bool bilingualSideBySide() const { return bilingualLayout == "columns"; }

    int  jpegQuality = 90;
    int  threadCount = 0;                   // 0 = auto, used in M8

    bool embedTextLayer = true;             // M4
    bool embedBookmarks = true;             // M4

    bool drawRuling     = true;
    std::string rulingStyle = "dotted";     // none | dotted | dashed
    bool whiteText      = false;            // invert finished page: black bg, white ink
    // Synthetic embolden is always on: documents that ask for bold but have no
    // real Bold face get FT_GlyphSlot_Embolden at render time. Faces that
    // already carry weight (Sans/Bold/embedded) are never double-emboldened.
    bool syntheticBold  = true;
    double contrastBoost = 0.08;            // absolute UI level ~1.6/20; 0.00..1.00 on the wire
    // Independent dark-enhancement for placed raster images (EPUB/MD/vertical
    // illustrations). Text keeps contrastBoost; images use their own, much
    // gentler curve so light-novel plates are not crushed to unreadable high
    // contrast. Same 0.00..1.00 wire scale as contrastBoost; default ~identity.
    double imageContrastBoost = 0.0;
    double strokeExpand  = 0.0;             // UI levels 0..10; 0.00..0.10, max = +1px

    // PDF raster-only image processing. EPUB/Markdown retain contrastBoost.
    bool pdfTrim = true;
    bool pdfAutoCuts = false; // Allow explicit automatic header/footer cuts even without white-border trimming.
    // PDF raster: output orientation follows the source (most pages
    // landscape -> pageWidth/pageHeight swap). Ignored with splitLandscape.
    bool pdfAutoOrientation = true;
    // PDF raster: landscape output pages whatever the source, so small print
    // scales up to the long side of the screen and tall pages are cut onto
    // several output pages. Overrides pdfAutoOrientation; ignored with
    // splitLandscape.
    bool pdfLandscape = false;
    // PDF raster: recognize text (PP-OCRv5, ocr/ppocr.h) on pages without a
    // text layer and write it as the page's invisible text layer.
    bool pdfOcr = false;
    // PDF raster: treat the source's embedded text as absent (bad OCR from a
    // scanner). Cuts, columns, seams and line spacing then work from pixels,
    // the source text is not copied, and with pdfOcr every page is recognized.
    bool pdfIgnoreText = false;
    // Disk cache of OCR results (ocr/pdf_ocr.h), one file per source
    // document; a later conversion in either PDF mode reuses it. Empty: the
    // system temp directory when it exists (desktop), otherwise no cache.
    std::string ocrCacheDir;
    // Document preview only (render/document_preview.h): OCR of a page missing
    // from ocrCacheDir goes into this directory, never into ocrCacheDir. Empty:
    // preview OCR results are not kept on disk.
    std::string previewOcrCacheDir;
    int pdfHeaderCutPercent = -1; // -1: repeated edge detection; 0: keep header
    int pdfFooterCutPercent = -1;
    int pdfMaxOutputPages = 0; // preview limit; 0 converts the whole input
    bool epubIndexOnly = false;      // ink_extract: navigation without spine content
    std::string epubPreviewChapter; // opaque navigation target from the index
    int pdfPreviewSourcePage = -1; // preview only: source page to render first
    int pdfWatermarkThreshold = 0;
    // 0 means derive a conservative Gamma from contrastBoost.
    double pdfGamma = 0.0;
    // 0.5..2.0; 2.0 forces ink to pure black (render/pdf_bitmap_processor.h).
    double pdfContrast = 1.0;
    // PDF raster-only ink expansion, same 0.00..0.10 scale as strokeExpand
    // (0.10 = one full 3x3 expansion). Kept apart from strokeExpand so the
    // text typography setting and the PDF setting never overwrite each other.
    double pdfStroke = 0.0;
    // PDF raster-only tone of pictures. Pages are split into ink (text, lines,
    // rules, scans) and base (pictures, filled backgrounds); pdfGamma,
    // pdfContrast and pdfStroke act on the ink only, backgrounds keep their
    // gray and pictures take this curve. Same -0.50..1.00 scale and curve as
    // imageContrastBoost; 0 keeps the picture's own tones. -1 turns the
    // split off: the whole page takes the text curve, as before 2026-10-25.
    double pdfImageContrast = 0.0;
    // PDF raster-only tone of the other base content (filled boxes, bands,
    // shadings), -1..1: below 0 fades toward white (-1 removes them), above 0
    // darkens with gamma up to 3; 0 keeps their gray. Ignored without split.
    double pdfFillTone = 0.0;
    int pdfScanClarity = 0;  // 0..10, scan-only edge enhancement
    int pdfScanClean = 0;    // 0..10, local paper normalization
    // PDF raster page segmentation. 0 = whole body scaled to the output width;
    // 1 = auto-detect two-column bands (papers) and emit left then right column.
    int pdfColumns = 0;
    // PDF raster line re-spacing (reading presets in page-image mode). 0 keeps
    // the source spacing. Otherwise blank rows between text lines are added or
    // removed so the baseline pitch is pdfLineHeight x font size, with
    // pdfParaSpacingEm more before detected paragraphs. Glyphs keep their
    // shape and position within the line; figures and formulas keep their
    // inner spacing. JSON "pdfPreset" fills both from the reading preset table.
    double pdfLineHeight = 0.0;
    double pdfParaSpacingEm = 0.0;

    // Reader-style footer: thin progress bar above "N / Total" (bottom-left)
    // and "P%" (bottom-right). Layouts reserve the band (footerReservePx) out
    // of the text area; PageRaster and the MuPDF EPUB path draw it after body
    // tone/stroke processing and before night inversion.
    bool        footerProgress = false;
    // Page background image: decoded once, grayscaled, cover-scaled to the full
    // page and reused for every page. Empty = plain white background.
    // contrastBoost and strokeExpand do not apply to it.
    std::string backgroundPath;

    bool comicModeExplicit = false;         // absent comicMode lets MOBI choose by content
    bool comicMode      = false;            // comic/manga input: skip text layout, extract images

    // Reading preset name ("note"/"publish"/"web"/"fresh"), empty = none.
    // Affects post-parse transforms for TXT/MD input.
    std::string preset;

    EpubEngine epubEngine = EpubEngine::Auto;  // EPUB text layout engine (see above)
    PdfMode    pdfMode    = PdfMode::Raster;   // PDF input mode (see above)
    PageCodec  pageCodec  = PageCodec::Auto;   // text-page image codec (see above)
    ZhConvert  zhConvert  = ZhConvert::None;   // Original, Simplified to Traditional, or Traditional to Simplified.

    // Dithering (comic mode): 0=none, 1=bayer, 2=floyd-steinberg
    int  ditherAlgo     = 0;
    int  ditherLevels   = 16;               // target grayscale levels for dithering

    // Comic resize: 0 = no resize (passthrough), >0 = scale to fit
    int  comicResizeW   = 0;
    int  comicResizeH   = 0;

    // Comic tone: -10..10, gamma 2^(level/10) on gray (black and white stay
    // fixed). Negative lightens dark scans for e-ink, positive darkens; 0 keeps
    // the source pixels.
    int  comicTone      = 0;
    // Drop pages whose image is blank (ink below 0.15% of the page), such as
    // white spacer pages in fixed-layout comics.
    bool comicSkipBlank = true;
    // White margin added above and below every output image, percent of its
    // height (0..25). Readers fit each CBZ image to the screen, so the comic
    // shows smaller with blank bands instead of filling a large screen.
    int  comicMarginPercent = 0;
    // Two comic pages side by side in one output image: 0 off, 1 left to
    // right, 2 right to left (manga). The first page (cover) and pages that
    // are already wider than tall stay alone; a lone page sits centred on a
    // two-page-wide canvas so every spread image has the same shape.
    int  comicSpread    = 0;
    // Pages wider than tall (double-page spreads) cut down the middle into
    // two portrait images, so a portrait reader shows each half at full
    // screen size instead of splitting the page itself: 0 off, 1 right half
    // first (manga), 2 left half first. Not applied while comicSpread joins
    // pages.
    int  comicSplitSpread = 0;

    // Optional stable identity of the caller's original source file
    // (path|mtime|size). Lets the pipeline reuse parse/layout across
    // restyles even when the bytes were staged to a temp path.
    std::string sourceIdentity;

    // Test aid: when set, every finished page bitmap of a PDF output is also
    // written as a grey JPEG (at jpegQuality, page size) under
    // <pageImageDir>/<output stem>-<id>/, with a manifest.json. The id goes
    // into the PDF trailer /ID so a reader can find the folder after the PDF
    // is renamed or copied. Only delivered jobs publish their page images.
    std::string pageImageDir;
    std::string pageImageOutput;  // Internal final PDF path when the output is staged.

    // One-off render that must leave the document cached between conversions
    // in place: the plugin's background editor renders a layout sample while a
    // book may be loaded. Not in any fingerprint, it changes no output.
    bool keepSession = false;
};

// Maps a reading-order page onto the written PDF order. Reverse is an
// involution, so the same helper converts source→output and output→source.
inline int outputPageIndex0(int pageIndex0, int pageCount, bool reversePages) {
    if (!reversePages || pageCount <= 0) return pageIndex0;
    return pageCount - 1 - pageIndex0;
}

bool parseOptions(const std::string& json, Options* out, std::string* errMsg);

// Footer geometry shared by the layouts and renderers. The single-row footer
// sits right at the Supernote native indicator baseline (~1.2% from the bottom
// edge), independently of the user's text margin. Type scales gently with body
// size and clamps proportionally to screen resolution.
inline double footerFontPx(const Options& o) {
    const double refSide = std::min(o.pageWidth, o.pageHeight);
    const double scale = refSide > 0.0 ? (refSide / 1440.0) : 1.0;
    const double minPx = std::max(9.0, 18.0 * scale);
    const double maxPx = std::max(12.0, 26.0 * scale);
    return std::clamp(o.fontSize * 0.46, minPx, maxPx);
}
inline int footerReservePx(const Options& o) {
    return o.footerProgress ? (int)std::ceil(footerFontPx(o) * 1.8) : 0;
}
inline int footerBottomInsetPx(const Options& o) {
    return std::max(6, (int)std::lround(o.pageHeight * 0.012));
}
inline int footerHorizontalInsetPx(const Options& o) {
    const double logicalPageWidth = o.pageWidth > o.pageHeight ? 256.0 : 192.0;
    return (int)std::lround(6.0 * o.pageWidth / logicalPageWidth);
}
inline int footerContentBottomInsetPx(const Options& o) {
    if (!o.footerProgress) return o.marginBottom;
    return std::max(o.marginBottom, footerBottomInsetPx(o) + footerReservePx(o));
}

}  // namespace docucraft

#endif  // DOCUCRAFT_OPTIONS_H_
