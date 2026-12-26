#include "pipeline/session_cache.h"
#include "pipeline/pipeline_utils.h"
#include "util/cancel.h"

#include <array>
#include <fstream>
#include <sstream>

namespace docucraft {

std::string fileIdentity(const std::filesystem::path& input) {
    std::error_code ec;
    const auto mtime = std::filesystem::last_write_time(input, ec);
    if (ec) return input.u8string() + "|unavailable";
    const auto size = std::filesystem::file_size(input, ec);
    if (ec) return input.u8string() + "|unavailable";
    char buf[80];
    std::snprintf(buf, sizeof(buf), "|%llu|%llu",
                  (unsigned long long)mtime.time_since_epoch().count(),
                  (unsigned long long)size);
    return input.u8string() + buf;
}

namespace {
// Include long paths and all typography options without fixed-buffer
// truncation. Platform font bytes can change while the path stays empty.
std::string typography(const Options& o) {
    std::ostringstream out;
    out.precision(17);
    out << o.pageWidth << 'x' << o.pageHeight << '|' << o.marginLeft << '|' << o.marginRight
        << '|' << o.marginTop << '|' << o.marginBottom << '|' << o.fontSize << '|' << o.lineHeightMul
        << '|' << o.paragraphSpacing << '|' << o.firstLineIndentChars << '|' << int(o.orientation)
        << '|' << o.noteSide << '|' << o.notePercent << '|' << o.noteGap
        << '|' << o.preset << '|' << o.splitLandscape << o.footerProgress << o.whiteText
        << o.bilingual << o.bilingualLayout << o.syntheticBold << o.drawRuling;
    for (double scale : o.headingScale) out << '|' << scale;
    // A replacement font can invalidate glyph indices as well as the final PDF.
    for (auto path : {&o.fontPath, &o.fontPathBold, &o.fontPathItalic, &o.fontPathMono,
                      &o.fontPathSans, &o.fontPathKai, &o.fontPathFallback, &o.backgroundPath}) {
        const auto id = path->empty() ? std::string{} : fileIdentity(std::filesystem::u8path(*path));
        out << '|' << id.size() << ':' << id;
    }
    for (auto font : {&o.fontData, &o.fontDataBold, &o.fontDataItalic, &o.fontDataMono,
                      &o.fontDataSans, &o.fontDataKai, &o.fontDataFallback}) {
        uint64_t hash = 1469598103934665603ull;
        for (uint8_t c : *font) hash = (hash ^ c) * 1099511628211ull;
        out << '|' << hash;
    }
    return out.str();
}

std::string optionsFingerprint(const Options& o) {
    std::ostringstream out;
    out.precision(17);
    out << typography(o) << '|' << o.jpegQuality << '|' << int(o.pageCodec)
        << '|' << o.spreadGap << '|' << o.spreadLeftOnTop
        << '|' << o.embedTextLayer << o.embedBookmarks << o.reversePages << o.rulingStyle
        << '|' << o.contrastBoost << '|' << o.strokeExpand << '|' << o.imageContrastBoost
        << '|' << o.comicMode << '|' << o.ditherAlgo << '|' << o.ditherLevels
        << '|' << o.comicResizeW << '|' << o.comicResizeH << '|' << o.comicTone
        << '|' << o.comicSkipBlank << '|' << o.comicMarginPercent << '|' << o.comicSpread
        << '|' << o.comicSplitSpread << '|' << int(o.epubEngine) << '|' << int(o.zhConvert)
        << '|' << int(o.pdfMode) << o.pdfTrim << o.pdfAutoCuts << o.pdfAutoOrientation << o.pdfLandscape
        << '|' << o.pdfHeaderCutPercent << '|' << o.pdfFooterCutPercent
        << '|' << o.pdfMaxOutputPages << '|' << o.pdfPreviewSourcePage
        << '|' << o.pdfWatermarkThreshold << '|' << o.pdfGamma << '|' << o.pdfContrast
        << '|' << o.pdfStroke << '|' << o.pdfImageContrast << '|' << o.pdfFillTone
        << '|' << o.pdfScanClarity << '|' << o.pdfScanClean
        << '|' << o.pdfColumns << '|' << o.pdfLineHeight << '|' << o.pdfParaSpacingEm
        << '|' << o.pdfOcr << o.pdfIgnoreText << '|' << o.ocrCacheDir
        << '|' << o.previewOcrCacheDir;
    return out.str();
}
}  // namespace

std::string parseFingerprint(const std::filesystem::path& in, const Options& opts) {
    const std::string ext = lowerExt(in);
    std::string s = ext;
    const bool comic = opts.comicMode
#if DOCUCRAFT_HAS_COMIC
        || ext == ".cbz" || ext == ".zip"
#endif
        ;
    if (isMobiExtension(ext) && !opts.comicModeExplicit && !comic) s += "|auto";
    else s += comic ? "|comic" : "|text";
    if (ext == ".pdf") {
        s += opts.pdfMode == PdfMode::Raster ? "|raster" : "|reflow";
        // Ignoring the text layer changes the parse even with the same OCR pages.
        if (opts.pdfIgnoreText) s += "|ignore-text";
        // Text reflow then parses this source page only.
        if (opts.pdfPreviewSourcePage >= 0) s += "|page" + std::to_string(opts.pdfPreviewSourcePage);
    }
    if (ext == ".txt") {
        if (opts.preset == "fresh") s += "|poetry";
        else if (opts.preset == "web") s += "|web";
        else s += "|normal";
    }
    if (ext == ".epub" && !comic) {
        const bool mupdf = opts.epubEngine != EpubEngine::Legacy
                        && opts.orientation == Orientation::HorizontalLtr
                        && opts.zhConvert == ZhConvert::None;
        s += mupdf ? "|mupdf" : "|legacy";
        if (opts.zhConvert != ZhConvert::None)
            s += opts.zhConvert == ZhConvert::S2T ? "|s2t" : "|t2s";
    } else if (opts.zhConvert != ZhConvert::None) {
        s += opts.zhConvert == ZhConvert::S2T ? "|s2t" : "|t2s";
    }
    if (!comic && opts.preset == "web") s += "|compact-normalize-v1";
    if (isBilingualJson(in)) s += "|bilingual-v1";
    return s;
}

std::string layoutFingerprint(const Options& o) { return typography(o); }

SessionCache& SessionCache::instance() {
    static SessionCache cache;
    return cache;
}

ConvertSession SessionCache::checkout(const std::filesystem::path& input, const Options& opts) {
    const auto key = opts.sourceIdentity.empty() ? fileIdentity(input) : opts.sourceIdentity;
    const auto fullKey = key + "|" + parseFingerprint(input, opts) + "|" + optionsFingerprint(opts);
    // Reflow consumes completed OCR pages even when recognition is off.
    // A cancelled or concurrent job may have added pages since publication.
    const bool reflow = !opts.comicMode && opts.pdfMode == PdfMode::Reflow && lowerExt(input) == ".pdf";
    ConvertSession result;
    if (!opts.keepSession) {
        std::lock_guard<std::mutex> guard(mutex_);
        if (cached_.fileKey == key) {
            result = cached_;
            // A mutable MuPDF engine has one owner at a time. An overlapping
            // call opens its own context instead of using an in-flight one.
            if (result.epub && result.epub.use_count() > 2) result.epub.reset();
            if (reflow || cached_.fullKey != fullKey || !opts.pageImageDir.empty())
                result.lastOutput.clear();
        }
    }
    result.fileKey = key;
    result.fullKey = fullKey;
    return result;
}

bool SessionCache::reuse(const ConvertSession& session, const std::filesystem::path& staged, Logger* log) {
    const auto& source = session.lastOutput;
    if (source.empty() || session.outputIdentity != fileIdentity(source)) return false;
    // The extension picks the format (a comic goes to CBZ or PDF): equal
    // options to another format are not the same output.
    if (lowerExt(source) != lowerExt(staged)) return false;
    std::ifstream in(source, std::ios::binary);
    if (!in) return false;
    std::ofstream out(staged, std::ios::binary);
    std::array<char, 65536> chunk;
    while (in && out && !currentJobCancelled()) {
        in.read(chunk.data(), chunk.size());
        out.write(chunk.data(), in.gcount());
    }
    out.close();
    if (in.bad() || !in.eof() || !out || session.outputIdentity != fileIdentity(source))
        return false;
    log->log(LogLevel::Info, "pipeline", "reused previous output (identical options)");
    return true;
}

ink_status_t SessionCache::publish(ConvertSession session, const std::filesystem::path& staged,
                                   const std::filesystem::path& output, bool keepSession) {
    // Rename and update the corresponding cache entry in the same order,
    // even when two jobs target the very same output filename.
    std::lock_guard<std::mutex> guard(mutex_);
    if (currentJobCancelled()) return INK_ERR_CANCELLED;
    std::error_code ec;
    std::filesystem::rename(staged, output, ec);
    if (ec) return INK_ERR_WRITE_OUTPUT;
    if (!keepSession) {
        session.lastOutput = output;
        session.outputIdentity = fileIdentity(output);
        std::swap(cached_, session);
    }
    return INK_OK;
}

}  // namespace docucraft
