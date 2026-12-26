#include "cli_args.h"

#include "docucraft/presets.h"

#include <cerrno>
#include <charconv>
#include <cmath>
#include <cstdlib>
#include <string_view>
#include <nlohmann/json.hpp>

namespace cli {
namespace {
bool parseInteger(std::string_view s, int* out) {
    if (s.empty()) return false;
    const auto end = s.data() + s.size();
    auto result = std::from_chars(s.data(), end, *out);
    return result.ec == std::errc{} && result.ptr == end;
}

bool validSize(int w, int h) {
    return w > 0 && h > 0 && w <= 16384 && h <= 16384 &&
           static_cast<int64_t>(w) * h <= 64 * 1024 * 1024;
}
}  // namespace

void usage(FILE* stream) {
#if DOCUCRAFT_HAS_TEXT_MODE
    std::fputs(
        "usage: docucraft-cli --input <path> --output <path>\n"
        "                   [--job-id name] [--text|--comic] [--ocr-cache <dir>] [--ocr-by-content]\n"
        "                   (--font <ttf> | --font-family <name>)\n"
        "                   [--font-fallback <p>|--font-fallback-family <name>]\n"
        "                   [--font-bold <p>] [--font-italic <p>] [--font-mono <p>]\n"
        "                   [--font-sans <p>|--font-sans-family <name>]\n"
        "                   [--font-kai <p>|--font-kai-family <name>]\n"
        "                   [--vertical] [--split-landscape] [--reverse-pages]\n"
        "                   [--bilingual] (side-by-side source/translation; forced for .bilingual.json)\n"
        "                   [--bilingual-layout stacked|columns] (default stacked: translation below\n"
        "                    each source block; columns: source left, translation right)\n"
        "                   [--page-width N] [--page-height N]\n"
        "                   [--font-size N] [--quality N] [--threads N]\n"
        "                   [--preset note|publish|web|fresh]\n"
        "                   [--epub-engine auto|mupdf|legacy]\n"
        "                   [--page-codec auto|jpeg|flate]\n"
        "                   [--pdf-reflow|--pdf-raster]\n"
        "                   [--pdf-trim|--pdf-no-trim]\n"
        "                   [--pdf-orientation auto|keep] (auto: landscape sources give landscape pages)\n"
        "                   [--pdf-landscape] (landscape pages: small print scales up, pages are cut to fit)\n"
        "                   [--pdf-ocr] (recognize text on pages without a text layer)\n"
        "                   [--pdf-ignore-text] (drop the source text layer; OCR every page with --pdf-ocr)\n"
        "                   [--pdf-header-cut -1..40] [--pdf-footer-cut -1..40]\n"
        "                   [--pdf-max-output-pages N] (0=all)\n"
        "                   [--pdf-gamma 1.5..3] [--pdf-contrast 0.5..2.6]\n"
        "                   [--pdf-watermark 0|128..254] [--pdf-stroke 0..0.1]\n"
        "                   [--pdf-image-contrast -1|-0.5..1] (negative lifts shadows, -1 = no split)\n"
        "                   [--pdf-scan-clarity 0..10] [--pdf-scan-clean 0..10]\n"
        "                   [--pdf-fill-tone -1..1] (filled boxes: -1 white, 0 original, 1 darker)\n"
        "                   [--pdf-columns off|auto]\n"
        "                   [--pdf-preset web|publish|fresh|note] (page-image line spacing)\n"
        "                   [--pdf-line-height F] [--pdf-para-spacing F(em)] (0 = source spacing)\n"
        "                   [--line-height F] [--paragraph-spacing F(em)]\n"
        "                   [--indent F(chars)]\n"
        "                   [--margin U] [--margin-left U] [--margin-right U]\n"
        "                   [--margin-top U] [--margin-bottom U]\n"
        "                   [--margin-{left,right,top,bottom}-px N] [--background <image>]\n"
        "                   [--no-ruling|--ruling-style none|dotted|dashed] [--bold|--no-bold]\n"
        "                   [--footer] [--contrast F] [--image-contrast F] [--stroke F]\n"
        "                   [--white-text] [--no-bookmarks]\n"
        "                   [--zh-convert none|s2t|t2s]\n"
        "                   [--page-images <dir>]  (keep each page bitmap as JPEG)\n"
        "                   [--comic] [--dither bayer|fs] [--dither-levels N]\n"
        "                   [--resize WxH] [--comic-tone -10..10] [--comic-keep-blank]\n"
        "                   [--comic-margin 0..25] [--comic-spread off|ltr|rtl]\n"
        "                   [--comic-split off|rtl|ltr]\n"
        "note print mode:   --print --input <image-dir> --output <pdf>\n"
        "                   [--paper A4|A5|A6] [--print-layout single|2up|4up]\n"
        "                   [--print-dpi N] [--print-quality N]\n"
        "annotation mode:   --annotation-packet <hcan> --input <pdf> --output <pdf>\n"
        "                   [--annotation-author <name>] [--marker-opacity F]\n"
        "extract mode:      --extract <dir> --input <txt|md|epub|docx|mobi|prc|azw3|kf8|pdf> [--pdf-ocr]\n"
        "                   (translation source: <dir>/source.json + img_N.*)\n",
        stream);
#else
    std::fputs(
        "usage: docucraft-cli --input <path> --output <path>\n"
        "                   [--dither bayer|fs] [--dither-levels N]\n"
        "                   [--resize WxH] [--comic-tone -10..10] [--comic-keep-blank]\n"
        "                   [--comic-margin 0..25] [--comic-spread off|ltr|rtl]\n"
        "                   [--comic-split off|rtl|ltr]\n"
        "note print mode:   --print --input <image-dir> --output <pdf>\n"
        "                   [--paper A4|A5|A6] [--print-layout single|2up|4up]\n"
        "                   [--print-dpi N] [--print-quality N]\n"
        "annotation mode:   --annotation-packet <hcan> --input <pdf> --output <pdf>\n"
        "  (text mode disabled; comic-only build)\n",
        stream);
#endif
    std::fputs(
        "input aliases:     --docx FILE | --mobi FILE | --azw3 FILE\n"
        "ebook detection:   --detect-mode FILE (MOBI/PRC/AZW3/KF8)\n"
        "built-in samples:  --preview-text FILE.pgm | --preview-sample FILE.pgm [--locale LANG]\n"
        "                   --preview-pdf-tone FILE.pgm | --preview-comic FILE.pgm [--page-index N]\n"
        "                   --preview-document FILE.pgm --input FILE.pdf [--page-index N]\n"
        "information:       --version | --list-fonts [filter]\n"
#ifdef _WIN32
        "                   --list-fonts-gdi [filter]\n"
#endif
        , stream);
}

bool parseArgs(int argc, char** argv, Args* out) {
    for (int i = 1; i < argc; ++i) {
        std::string a = argv[i];
        auto need = [&](std::string* dst) -> bool {
            if (i + 1 >= argc) return false;
            if (std::string_view(argv[i + 1]).substr(0, 2) == "--") return false;
            *dst = argv[++i];
            return true;
        };
        auto needI = [&](int* dst) -> bool {
            if (i + 1 >= argc) return false;
            return parseInteger(argv[++i], dst);
        };
        auto needD = [&](double* dst) -> bool {
            if (i + 1 >= argc) return false;
            char* end = nullptr;
            const char* value = argv[++i];
            errno = 0;
            *dst = std::strtod(value, &end);
            return errno == 0 && end != value && !*end && std::isfinite(*dst) &&
                   std::abs(*dst) <= 1000000;
        };

        if (a == "--input" || a == "--docx" || a == "--mobi" || a == "--azw3" ||
            a == "--detect-mode") {
            if (!out->input.empty() || !need(&out->input)) return false;
            out->detectMode = a == "--detect-mode";
        }
        else if (a == "--job-id") { if (!need(&out->jobId)) return false; }
#ifdef _WIN32
        else if (a == "--cancel-event") { if (!need(&out->cancelEvent)) return false; }
#endif
        else if (a == "--locale") { if (!need(&out->locale)) return false; }
        else if (a == "--ocr-by-content") { out->ocrByContent = true; }
        else if (a == "--ocr-cache") { if (!need(&out->ocrCacheDir)) return false; }
        else if (a == "--page-index") { if (!needI(&out->pageIndex)) return false; }
        else if (a == "--preview-text" || a == "--preview-sample" ||
                 a == "--preview-pdf-tone" || a == "--preview-comic" ||
                 a == "--preview-document") {
            if (out->preview != Preview::None || !out->output.empty() ||
                !need(&out->output)) return false;
            out->preview = a == "--preview-pdf-tone" ? Preview::Pdf :
                           a == "--preview-comic" ? Preview::Comic :
                           a == "--preview-document" ? Preview::Document : Preview::Text;
        }
        else if (a == "--output")         { if (!out->output.empty() || !need(&out->output))    return false; }
        else if (a == "--annotation-packet") { if (!need(&out->annotationPacket)) return false; }
        else if (a == "--annotation-author") { if (!need(&out->annotationAuthor)) return false; }
        else if (a == "--marker-opacity") { if (!needD(&out->markerOpacity)) return false; }
#if DOCUCRAFT_HAS_TEXT_MODE
        else if (a == "--font")           { if (!need(&out->font))      return false; }
        else if (a == "--font-family")    { if (!need(&out->fontFamily)) return false; }
        else if (a == "--font-fallback")  { if (!need(&out->fontFallback)) return false; }
        else if (a == "--font-fallback-family") { if (!need(&out->fontFallbackFamily)) return false; }
        else if (a == "--font-bold")      { if (!need(&out->fontBold))  return false; }
        else if (a == "--font-italic")    { if (!need(&out->fontItalic)) return false; }
        else if (a == "--font-mono")      { if (!need(&out->fontMono))  return false; }
        else if (a == "--font-sans")      { if (!need(&out->fontSans)) return false; }
        else if (a == "--font-sans-family") { if (!need(&out->fontSansFamily)) return false; }
        else if (a == "--font-kai")       { if (!need(&out->fontKai)) return false; }
        else if (a == "--font-kai-family") { if (!need(&out->fontKaiFamily)) return false; }
        else if (a == "--page-width")     { if (!needI(&out->pageWidth))  return false; }
        else if (a == "--page-height")    { if (!needI(&out->pageHeight)) return false; }
        else if (a == "--margin")         { if (!needD(&out->marginU)) return false; }
        else if (a == "--margin-left")    { if (!needD(&out->marginLeftU)) return false; }
        else if (a == "--margin-right")   { if (!needD(&out->marginRightU)) return false; }
        else if (a == "--margin-top")     { if (!needD(&out->marginTopU)) return false; }
        else if (a == "--margin-bottom")  { if (!needD(&out->marginBottomU)) return false; }
        else if (a == "--margin-left-px")   { if (!needI(&out->marginLeftPx)) return false; }
        else if (a == "--margin-right-px")  { if (!needI(&out->marginRightPx)) return false; }
        else if (a == "--margin-top-px")    { if (!needI(&out->marginTopPx)) return false; }
        else if (a == "--margin-bottom-px") { if (!needI(&out->marginBottomPx)) return false; }
        else if (a == "--line-height")    { if (!needD(&out->lineHeight)) return false; }
        else if (a == "--paragraph-spacing") { if (!needD(&out->paragraphSpacingEm)) return false; }
        else if (a == "--indent")         { if (!needD(&out->indentChars)) return false; }
        else if (a == "--preset")         { if (!need(&out->preset)) return false; }
        else if (a == "--epub-engine") {
            std::string val;
            if (!need(&val)) return false;
            if (val != "auto" && val != "mupdf" && val != "legacy") {
                std::fprintf(stderr, "unknown epub engine: %s (use auto|mupdf|legacy)\n", val.c_str());
                return false;
            }
            out->epubEngine = val;
        }
        else if (a == "--page-codec") {
            std::string val;
            if (!need(&val)) return false;
            if (val != "auto" && val != "jpeg" && val != "flate") {
                std::fprintf(stderr, "unknown page codec: %s (use auto|jpeg|flate)\n", val.c_str());
                return false;
            }
            out->pageCodec = val;
        }
        else if (a == "--font-size")      { if (!needD(&out->fontSize))   return false; }
        else if (a == "--quality")        { if (!needI(&out->quality))    return false; }
        else if (a == "--threads")        { if (!needI(&out->threads))    return false; }
        else if (a == "--vertical")       { out->vertical = true; }
        else if (a == "--split-landscape"){ out->splitLandscape = true; }
        else if (a == "--bilingual")      { out->bilingual = true; }
        else if (a == "--bilingual-layout") {
            if (!need(&out->bilingualLayout)) return false;
            if (out->bilingualLayout != "columns" && out->bilingualLayout != "stacked") {
                std::fprintf(stderr, "--bilingual-layout expects stacked or columns\n");
                return false;
            }
        }
        else if (a == "--extract")        { if (!need(&out->extractDir)) return false; }
        else if (a == "--reverse-pages")  { out->reversePages = true; }
        else if (a == "--white-text")     { out->whiteText = true; }
        else if (a == "--no-bookmarks")   { out->embedBookmarks = false; }
        else if (a == "--bold")           { out->syntheticBold = true; }
        else if (a == "--no-bold")        { out->syntheticBold = false; }
        else if (a == "--footer")         { out->footerProgress = true; }
        else if (a == "--background")     { if (!need(&out->backgroundPath)) return false; }
        else if (a == "--page-images")    { if (!need(&out->pageImageDir)) return false; }
        else if (a == "--zh-convert") {
            std::string val;
            if (!need(&val)) return false;
            if (val != "none" && val != "s2t" && val != "t2s") {
                std::fprintf(stderr, "unknown zh-convert: %s (use none|s2t|t2s)\n", val.c_str());
                return false;
            }
            out->zhConvert = val;
        }
        else if (a == "--no-ruling")     { out->drawRuling = false; }
        else if (a == "--ruling-style") {
            if (!need(&out->rulingStyle)) return false;
            if (out->rulingStyle != "none" && out->rulingStyle != "dotted"
                && out->rulingStyle != "dashed") return false;
            out->drawRuling = out->rulingStyle != "none";
        }
        else if (a == "--contrast")       { if (!needD(&out->contrastBoost)) return false; }
        else if (a == "--image-contrast") { if (!needD(&out->imageContrastBoost)) return false; }
        else if (a == "--stroke")         { if (!needD(&out->strokeExpand)) return false; }
        else if (a == "--pdf-header-cut") { if (!needI(&out->pdfHeaderCutPercent)) return false; }
        else if (a == "--pdf-footer-cut") { if (!needI(&out->pdfFooterCutPercent)) return false; }
        else if (a == "--pdf-max-output-pages") { if (!needI(&out->pdfMaxOutputPages)) return false; }
        else if (a == "--pdf-trim")      { out->pdfTrim = true; }
        else if (a == "--pdf-no-trim")   { out->pdfTrim = false; }
        else if (a == "--pdf-ocr")       { out->pdfOcr = true; }
        else if (a == "--pdf-ignore-text") { out->pdfIgnoreText = true; }
        else if (a == "--pdf-landscape")  { out->pdfLandscape = true; }
        else if (a == "--pdf-orientation" && i + 1 < argc) {
            const std::string v = argv[++i];
            if (v != "auto" && v != "keep") { std::fprintf(stderr, "--pdf-orientation expects auto|keep\n"); return false; }
            out->pdfAutoOrientation = v == "auto";
        }
        else if (a == "--pdf-watermark") { if (!needD(&out->pdfWatermarkThreshold)) return false; }
        else if (a == "--pdf-gamma")    { if (!needD(&out->pdfGamma)) return false; }
        else if (a == "--pdf-contrast") { if (!needD(&out->pdfContrast)) return false; }
        else if (a == "--pdf-stroke")   { if (!needD(&out->pdfStroke)) return false; }
        else if (a == "--pdf-image-contrast") { if (!needD(&out->pdfImageContrast)) return false; }
        else if (a == "--pdf-scan-clarity") { if (!needI(&out->pdfScanClarity)) return false; }
        else if (a == "--pdf-scan-clean") { if (!needI(&out->pdfScanClean)) return false; }
        else if (a == "--pdf-fill-tone") { if (!needD(&out->pdfFillTone)) return false; }
        else if (a == "--pdf-preset") {
            if (!need(&out->pdfPreset)) return false;
            if (!docucraft::findReadingPreset(out->pdfPreset.c_str())) {
                std::fprintf(stderr, "--pdf-preset expects web|publish|fresh|note\n");
                return false;
            }
        }
        else if (a == "--pdf-line-height")  { if (!needD(&out->pdfLineHeight)) return false; }
        else if (a == "--pdf-para-spacing") { if (!needD(&out->pdfParaSpacingEm)) return false; }
        else if (a == "--pdf-columns") {
            std::string v;
            if (!need(&v)) return false;
            if (v == "auto") out->pdfColumns = 1;
            else if (v == "off") out->pdfColumns = 0;
            else { std::fprintf(stderr, "--pdf-columns expects auto|off\n"); return false; }
        }
        else if (a == "--comic") { out->bookMode = BookMode::Comic; }
        else if (a == "--text")  { out->bookMode = BookMode::Text; }
        else if (a == "--pdf-raster")    { out->pdfMode = "raster"; }
        else if (a == "--pdf-reflow")    { out->pdfMode = "reflow"; }
#endif
        else if (a == "--print")         { out->printMode = true; }
        else if (a == "--paper")         { if (!need(&out->paper)) return false; }
        else if (a == "--print-layout")  { if (!need(&out->printLayout)) return false; }
        else if (a == "--print-dpi")     { if (!needI(&out->printDpi)) return false; }
        else if (a == "--print-quality") { if (!needI(&out->quality)) return false; }
        else if (a == "--dither") {
            std::string val;
            if (!need(&val)) return false;
            if (val == "bayer")     out->ditherAlgo = 1;
            else if (val == "fs")   out->ditherAlgo = 2;
            else { std::fprintf(stderr, "unknown dither: %s (use bayer or fs)\n", val.c_str()); return false; }
        }
        else if (a == "--dither-levels") { if (!needI(&out->ditherLevels)) return false; }
        else if (a == "--comic-tone")    { if (!needI(&out->comicTone)) return false; }
        else if (a == "--comic-keep-blank") { out->comicSkipBlank = false; }
        else if (a == "--comic-margin")  { if (!needI(&out->comicMargin)) return false; }
        else if (a == "--comic-spread")  {
            if (i + 1 >= argc) return false;
            const std::string v = argv[++i];
            if (v == "off") out->comicSpread = 0;
            else if (v == "ltr") out->comicSpread = 1;
            else if (v == "rtl") out->comicSpread = 2;
            else return false;
        }
        else if (a == "--comic-split")  {
            if (i + 1 >= argc) return false;
            const std::string v = argv[++i];
            if (v == "off") out->comicSplit = 0;
            else if (v == "rtl") out->comicSplit = 1;
            else if (v == "ltr") out->comicSplit = 2;
            else return false;
        }
        else if (a == "--resize") {
            std::string val;
            if (!need(&val)) return false;
            auto xpos = val.find('x');
            if (xpos == std::string::npos) xpos = val.find('X');
            if (xpos == std::string::npos) { std::fprintf(stderr, "resize format: WxH\n"); return false; }
            if (!parseInteger(val.substr(0, xpos), &out->comicResizeW) ||
                !parseInteger(val.substr(xpos + 1), &out->comicResizeH) ||
                !validSize(out->comicResizeW, out->comicResizeH)) return false;
        }
        else if (a == "-h" || a == "--help") { return false; }
        else { std::fprintf(stderr, "unknown arg: %s\n", a.c_str()); return false; }
    }
    if (out->jobId.empty() || out->jobId.find_first_of("[]\r\n") != std::string::npos ||
        !validSize(out->pageWidth, out->pageHeight) || out->pageIndex < 0 ||
        out->fontSize <= 0 || out->fontSize > 16384 || out->printDpi > 1200 ||
        (!out->preset.empty() && !docucraft::findReadingPreset(out->preset.c_str())))
        return false;
    const int actions = int(out->preview != Preview::None) + int(out->detectMode) +
        int(out->printMode) + int(!out->annotationPacket.empty()) + int(!out->extractDir.empty());
    if (actions > 1) return false;
    if (out->preview == Preview::Document) return !out->input.empty() && !out->output.empty();
    if (out->preview != Preview::None) return out->input.empty() && !out->output.empty();
    if (out->input.empty()) return false;
    if (out->detectMode) return out->output.empty();
    return !out->output.empty() || !out->extractDir.empty();
}

// All jobs, including fonts obtained from Windows memory, use the same
// wire options. The core resolves presets and clamps minimum margins once.
std::string buildOptionsJson(const Args& a) {
    nlohmann::json j = {
        {"fontPath", a.font}, {"fontPathBold", a.fontBold}, {"fontPathItalic", a.fontItalic},
        {"fontPathMono", a.fontMono}, {"fontPathSans", a.fontSans}, {"fontPathKai", a.fontKai},
        {"fontPathFallback", a.fontFallback}, {"pageWidth", a.pageWidth}, {"pageHeight", a.pageHeight},
        {"pdfTrim", a.pdfTrim}, {"pdfAutoOrientation", a.pdfAutoOrientation},
        {"pdfLandscape", a.pdfLandscape}, {"pdfOcr", a.pdfOcr}, {"pdfIgnoreText", a.pdfIgnoreText},
        {"ocrCacheDir", a.ocrCacheDir}, {"pdfHeaderCutPercent", a.pdfHeaderCutPercent},
        {"pdfFooterCutPercent", a.pdfFooterCutPercent}, {"pdfMaxOutputPages", a.pdfMaxOutputPages},
        {"pdfWatermarkThreshold", std::lround(a.pdfWatermarkThreshold)}, {"pdfGamma", a.pdfGamma},
        {"pdfContrast", a.pdfContrast}, {"pdfStroke", a.pdfStroke},
        {"pdfScanClarity", a.pdfScanClarity}, {"pdfScanClean", a.pdfScanClean},
        {"pdfImageContrast", a.pdfImageContrast}, {"pdfFillTone", a.pdfFillTone},
        {"pdfColumns", a.pdfColumns}, {"pdfPreset", a.pdfPreset}, {"fontSize", a.fontSize},
        {"jpegQuality", a.quality}, {"threadCount", a.threads},
        {"orientation", a.vertical ? "vertical-rtl" : "horizontal"},
        {"splitLandscape", a.splitLandscape}, {"bilingual", a.bilingual},
        {"bilingualLayout", a.bilingualLayout}, {"reversePages", a.reversePages},
        {"whiteText", a.whiteText}, {"embedBookmarks", a.embedBookmarks},
        {"syntheticBold", a.syntheticBold}, {"footerProgress", a.footerProgress},
        {"backgroundPath", a.backgroundPath}, {"pageImageDir", a.pageImageDir},
        {"drawRuling", a.drawRuling}, {"rulingStyle", a.rulingStyle},
        {"contrastBoost", a.contrastBoost}, {"imageContrastBoost", a.imageContrastBoost},
        {"strokeExpand", a.strokeExpand}, {"ditherAlgo", a.ditherAlgo},
        {"ditherLevels", a.ditherLevels}, {"comicResizeW", a.comicResizeW},
        {"comicResizeH", a.comicResizeH}, {"comicTone", a.comicTone},
        {"comicSkipBlank", a.comicSkipBlank}, {"comicMarginPercent", a.comicMargin},
        {"comicSpread", a.comicSpread}, {"comicSplitSpread", a.comicSplit},
        {"epubEngine", a.epubEngine}, {"pdfMode", a.pdfMode}, {"pageCodec", a.pageCodec},
        {"zhConvert", a.zhConvert}, {"preset", a.preset}
    };
    if (!a.sourceIdentity.empty()) j["sourceIdentity"] = a.sourceIdentity;
    if (a.bookMode != BookMode::Auto) j["comicMode"] = a.bookMode == BookMode::Comic;
    if (a.pdfLineHeight >= 0) j["pdfLineHeight"] = a.pdfLineHeight;
    if (a.pdfParaSpacingEm >= 0) j["pdfParaSpacing"] = a.pdfParaSpacingEm;
    if (a.lineHeight > 0) j["lineHeightMul"] = a.lineHeight;
    if (a.paragraphSpacingEm >= 0) j["paragraphSpacing"] = a.paragraphSpacingEm * a.fontSize;
    if (a.indentChars >= 0) j["firstLineIndentChars"] = a.indentChars;
    auto margin = [&](const std::string& key, double u, int px, double minU) {
        if (u >= 0) j[key + "U"] = u;
        else if (px >= 0) j[key] = px;
        else if (a.marginU >= 0) j[key + "U"] = a.marginU;
        else if (a.preset.empty()) j[key + "U"] = minU;
    };
    margin("marginLeft", a.marginLeftU, a.marginLeftPx, docucraft::kMinHorizontalMarginU);
    margin("marginRight", a.marginRightU, a.marginRightPx, docucraft::kMinHorizontalMarginU);
    margin("marginTop", a.marginTopU, a.marginTopPx, docucraft::kMinTopBottomMarginU);
    margin("marginBottom", a.marginBottomU, a.marginBottomPx, docucraft::kMinTopBottomMarginU);
    return j.dump();
}

}  // namespace cli
