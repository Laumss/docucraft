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
    double marginU       = -1.0;
    double marginLeftU   = -1.0;
    double marginRightU  = -1.0;
    double marginTopU    = -1.0;
    double marginBottomU = -1.0;
    int    marginLeftPx   = -1;
    int    marginRightPx  = -1;
    int    marginTopPx    = -1;
    int    marginBottomPx = -1;
    double lineHeight  = -1.0;
    double paragraphSpacingEm = -1.0;
    double indentChars = -1.0;
    std::string preset;
    std::string epubEngine = "auto";
    std::string pdfMode    = "raster";
    std::string pageCodec  = "auto";
    double fontSize    = 22.0;
    int    quality     = 90;
    int    threads     = 0;
    bool   vertical    = false;
    bool   splitLandscape = false;
    bool   bilingual = false;
    std::string bilingualLayout = "stacked";
    std::string extractDir;
    bool   reversePages   = false;
    bool   whiteText      = false;
    bool   embedBookmarks = true;
    bool   syntheticBold  = true;
    bool   footerProgress = false;
    std::string backgroundPath;
    std::string pageImageDir;
    std::string zhConvert = "none";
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
    std::string pdfPreset;
    double pdfLineHeight = -1.0;
    double pdfParaSpacingEm = -1.0;
#if DOCUCRAFT_HAS_TEXT_MODE
    BookMode bookMode = BookMode::Auto;
#else
    BookMode bookMode = BookMode::Comic;
#endif
    int    ditherAlgo     = 0;
    int    ditherLevels   = 16;
    int    comicResizeW   = 0;
    int    comicResizeH   = 0;
    int    comicTone      = 0;
    bool   comicSkipBlank = true;
    int    comicMargin    = 0;
    int    comicSpread    = 0;
    int    comicSplit     = 0;

    bool        printMode   = false;
    std::string paper       = "A4";
    std::string printLayout = "single";
    int         printDpi    = 300;

    std::string annotationPacket;
    std::string annotationAuthor = "DocuCraft CLI";
    double      markerOpacity = 0.38;
};

void usage(FILE* stream);
bool parseArgs(int argc, char** argv, Args* out);
std::string buildOptionsJson(const Args& args);

}
