#pragma once

#include <cstdio>
#include <string>

namespace cli {

enum class Preview { None, Text, Pdf, Comic, Document };
enum class BookMode { Auto, Text, Comic };

struct Args {
    std::string jobId = "cli";
    std::string cancelEvent;
    std::string locale = "zh-CN";
    std::string ocrCacheDir;
    bool ocrByContent = false;
    std::string sourceIdentity;
    Preview preview = Preview::None;
    int pageIndex = 0;
    bool detectMode = false;
    std::string input;
    std::string output;
    std::string font;
    std::string fontFamily;
    // Final broad-coverage system fallback. Kept as CLI fields for backwards
    // compatibility, but the GUI no longer exposes this as a typography slot.
    std::string fontFallback;
    std::string fontFallbackFamily;
    std::string fontBold;
    std::string fontItalic;
    std::string fontMono;
    std::string fontSans;
    std::string fontSansFamily;
    std::string fontKai;
    std::string fontKaiFamily;
    int    pageWidth   = 1920;
    int    pageHeight  = 2560;
    double marginU       = -1.0;     // common u override for all four sides
    double marginLeftU   = -1.0;
    double marginRightU  = -1.0;
    double marginTopU    = -1.0;
    double marginBottomU = -1.0;
    // Compatibility for historical raw-pixel CLI/remote jobs.
    int    marginLeftPx   = -1;
    int    marginRightPx  = -1;
    int    marginTopPx    = -1;
    int    marginBottomPx = -1;
    double lineHeight  = -1.0;      // -1 = use core default
    double paragraphSpacingEm = -1.0;  // paragraph gap in em, -1 = core default
    double indentChars = -1.0;      // first-line indent in em, -1 = off
    std::string preset;             // note|publish|web|fresh (iReader-derived)
    std::string epubEngine = "auto"; // auto|mupdf|legacy (EPUB text layout engine)
    std::string pdfMode    = "raster"; // reflow|raster (PDF input mode)
    std::string pageCodec  = "auto";   // auto|jpeg|flate (text-page image codec)
    double fontSize    = 22.0;
    int    quality     = 90;
    int    threads     = 0;
    bool   vertical    = false;
    bool   splitLandscape = false;
    bool   bilingual = false;   // side-by-side layout (forced for .bilingual.json input)
    std::string bilingualLayout = "stacked"; // columns | stacked (translation below each source block)
    std::string extractDir;     // --extract: write source.json + images, no PDF
    bool   reversePages   = false;
    bool   whiteText      = false;
    bool   embedBookmarks = true;
    bool   syntheticBold  = true;   // Enabled by default. Prefer a real bold face when available (see options.h).
    bool   footerProgress = false;  // Show the page number on the left of the footer and the percentage on the right.
    std::string backgroundPath;     // Scale the grayscale background to cover the page. An empty path gives a white background.
    std::string pageImageDir;       // --page-images saves a JPEG of each finished page for testing.
    std::string zhConvert = "none"; // none | s2t | t2s
    bool   drawRuling     = true;
    std::string rulingStyle = "dotted";
    double contrastBoost  = 0.10;
    double imageContrastBoost = 0.0;
    double strokeExpand   = 0.0;
    bool   pdfTrim = true;
    bool   pdfAutoOrientation = true;
    bool   pdfLandscape = false;
    bool   pdfOcr = false;
    bool   pdfIgnoreText = false;
    int pdfHeaderCutPercent = -1;
    int pdfFooterCutPercent = -1;
    int pdfMaxOutputPages = 0;
    double pdfWatermarkThreshold = 0.0;
    double pdfGamma = 0.0;
    double pdfContrast = 1.0;
    double pdfStroke = 0.0;
    double pdfImageContrast = 0.0;
    double pdfFillTone = 0.0;
    int pdfScanClarity = 0, pdfScanClean = 0;
    int    pdfColumns = 0;
    std::string pdfPreset;          // web|publish|fresh|note: line + paragraph spacing only
    double pdfLineHeight = -1.0;    // -1 = preset or source spacing
    double pdfParaSpacingEm = -1.0;
#if DOCUCRAFT_HAS_TEXT_MODE
    BookMode bookMode = BookMode::Auto;
#else
    BookMode bookMode = BookMode::Comic;
#endif
    int    ditherAlgo     = 0;              // 0=none, 1=bayer, 2=fs
    int    ditherLevels   = 16;
    int    comicResizeW   = 0;
    int    comicResizeH   = 0;
    int    comicTone      = 0;              // -10..10, <0 lighter
    bool   comicSkipBlank = true;
    int    comicMargin    = 0;              // percent, top and bottom
    int    comicSpread    = 0;              // 0 off, 1 ltr, 2 rtl
    int    comicSplit     = 0;              // cut spreads: 0 off, 1 right half first, 2 left half first

    // Note print mode (--print): input is a folder of exported page images.
    bool        printMode   = false;
    std::string paper       = "A4";         // A4 | A5 | A6
    std::string printLayout = "single";     // single | 2up | 4up
    int         printDpi    = 300;

    // Editable PDF annotation regression mode: input PDF + HCAN packet -> PDF.
    std::string annotationPacket;
    std::string annotationAuthor = "DocuCraft CLI";
    double      markerOpacity = 0.38;
};

void usage(FILE* stream);
bool parseArgs(int argc, char** argv, Args* out);
std::string buildOptionsJson(const Args& args);

}  // namespace cli
