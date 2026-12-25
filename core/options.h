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

enum class EpubEngine {
    Auto = 0,
    Mupdf,
    Legacy,
};

enum class PdfMode {
    Reflow = 0,
    Raster,
};

enum class PageCodec {
    Auto = 0,
    Jpeg,
    Flate,
};

enum class ZhConvert {
    None = 0,
    S2T,
    T2S,
};

struct NoteRegion {
    bool stacked = true;
    bool before = false;
    int divider = 0;

    bool crosses(float start, float end) const {
        return before ? start < divider : end > divider;
    }
};

struct Options {
    std::string fontPath;
    std::string fontPathBold;
    std::string fontPathItalic;
    std::string fontPathMono;
    std::string fontPathSans;
    std::string fontPathKai;

    std::string fontPathFallback;

    std::vector<uint8_t> fontData;
    std::vector<uint8_t> fontDataBold;
    std::vector<uint8_t> fontDataItalic;
    std::vector<uint8_t> fontDataMono;
    std::vector<uint8_t> fontDataSans;
    std::vector<uint8_t> fontDataKai;
    std::vector<uint8_t> fontDataFallback;

    int pageWidth    = 1920;
    int pageHeight   = 2560;
    int marginTop    = 120;
    int marginRight  = 134;
    int marginBottom = 120;
    int marginLeft   = 134;

    double fontSize       = 22.0;
    double lineHeightMul  = 1.6;
    double headingScale[6] = {2.0, 1.7, 1.45, 1.25, 1.1, 1.0};
    double paragraphSpacing = 6.0;
    double firstLineIndentChars = 0.0;

    Orientation orientation = Orientation::HorizontalLtr;
    bool        splitLandscape = false;
    int spreadGap = 0;
    bool spreadLeftOnTop = false;
    int spreadOffset() const { return pageWidth + (int)std::lround(pageWidth * (spreadGap / 100.0)); }

    int rasterRightX(int leftW, int rightW) const {
        const int reference = std::max(0, std::min(leftW, rightW) - marginLeft);
        return leftW + (int)std::lround(reference * (spreadGap / 100.0));
    }

    std::string noteSide = "auto";
    int notePercent = 42;
    int noteGap = 0;
    NoteRegion noteRegion() const {
        const bool stacked = noteSide == "top" || noteSide == "bottom" ||
            (noteSide != "left" && noteSide != "right" && pageHeight >= pageWidth);
        const bool before = noteSide == "top" || noteSide == "left";
        const int extent = stacked ? pageHeight : pageWidth;
        const int pos = (int)std::lround((double)extent * (before ? notePercent : 100 - notePercent) / 100.0);
        return {stacked, before, extent <= 1 ? 0 : std::clamp(pos, 1, extent - 1)};
    }
    bool        reversePages   = false;
    bool        bilingual      = false;
    std::string bilingualLayout = "stacked";
    bool bilingualSideBySide() const { return bilingualLayout == "columns"; }

    int  jpegQuality = 90;
    int  threadCount = 0;

    bool embedTextLayer = true;
    bool embedBookmarks = true;

    bool drawRuling     = true;
    std::string rulingStyle = "dotted";
    bool whiteText      = false;
    bool syntheticBold  = true;
    double contrastBoost = 0.08;
    double imageContrastBoost = 0.0;
    double strokeExpand  = 0.0;

    bool pdfTrim = true;
    bool pdfAutoCuts = false;
    bool pdfAutoOrientation = true;
    bool pdfLandscape = false;
    bool pdfOcr = false;
    bool pdfIgnoreText = false;
    std::string ocrCacheDir;
    std::string previewOcrCacheDir;
    int pdfHeaderCutPercent = -1;
    int pdfFooterCutPercent = -1;
    int pdfMaxOutputPages = 0;
    bool epubIndexOnly = false;
    std::string epubPreviewChapter;
    int pdfPreviewSourcePage = -1;
    int pdfWatermarkThreshold = 0;
    double pdfGamma = 0.0;
    double pdfContrast = 1.0;
    double pdfStroke = 0.0;
    double pdfImageContrast = 0.0;
    double pdfFillTone = 0.0;
    int pdfScanClarity = 0;
    int pdfScanClean = 0;
    int pdfColumns = 0;
    double pdfLineHeight = 0.0;
    double pdfParaSpacingEm = 0.0;

    bool        footerProgress = false;
    std::string backgroundPath;

    bool comicModeExplicit = false;
    bool comicMode      = false;

    std::string preset;

    EpubEngine epubEngine = EpubEngine::Auto;
    PdfMode    pdfMode    = PdfMode::Raster;
    PageCodec  pageCodec  = PageCodec::Auto;
    ZhConvert  zhConvert  = ZhConvert::None;

    int  ditherAlgo     = 0;
    int  ditherLevels   = 16;

    int  comicResizeW   = 0;
    int  comicResizeH   = 0;

    int  comicTone      = 0;
    bool comicSkipBlank = true;
    int  comicMarginPercent = 0;
    int  comicSpread    = 0;
    int  comicSplitSpread = 0;

    std::string sourceIdentity;

    std::string pageImageDir;
    std::string pageImageOutput;

    bool keepSession = false;
};

inline int outputPageIndex0(int pageIndex0, int pageCount, bool reversePages) {
    if (!reversePages || pageCount <= 0) return pageIndex0;
    return pageCount - 1 - pageIndex0;
}

bool parseOptions(const std::string& json, Options* out, std::string* errMsg);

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

}

#endif
