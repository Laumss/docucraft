#include "pipeline.h"

#include <mutex>
#include "pipeline/comic_pipeline.h"
#include "pipeline/epub_mupdf_pipeline.h"
#include "pipeline/extract_pipeline.h"
#include "pipeline/pipeline_utils.h"
#include "pipeline/session_cache.h"
#include "pipeline/text_pipeline.h"
#include "pdf/raster_reflow.h"
#include "util/cancel.h"
#if DOCUCRAFT_HAS_MOBI
#include "parser/ebook_mobi_parser.h"
#endif
#include "util/staging_area.h"
#if DOCUCRAFT_HAS_EPUB
#include "parser/epub_parser.h"
#endif

namespace docucraft {
namespace {
namespace fs = std::filesystem;

struct Progress {
    ink_progress_cb cb;
    void* data;
    static void forward(const char* id, int stage, int percent, void* user) {
        auto& progress = *static_cast<Progress*>(user);
        if (progress.cb && stage != INK_STAGE_DONE && !currentJobCancelled())
            progress.cb(id, stage, percent, progress.data);
    }
};

ink_status_t route(const fs::path& input, const fs::path& output, Options& opts,
                   const char* id, Progress& progress, Logger* log, ConvertSession& session) {
    const auto ext = lowerExt(input);
#if DOCUCRAFT_HAS_COMIC
    if (isMobiExtension(ext) && !opts.comicModeExplicit && !opts.comicMode) {
#if DOCUCRAFT_HAS_MOBI && DOCUCRAFT_HAS_TEXT_MODE
        opts.comicMode = isMobiComicBook(input);
        if (currentJobCancelled()) return INK_ERR_CANCELLED;
#else
        opts.comicMode = true;
#endif
    }
    if (opts.comicMode || isComicExtension(ext))
        return runComicPipeline(input, output, opts, id, Progress::forward, &progress, log, session);
#endif
#if DOCUCRAFT_HAS_TEXT_MODE
    if (isBilingualJson(input)) opts.bilingual = true;
    prepareTextOptions(opts, log);
    if (ext == ".pdf" && opts.pdfMode == PdfMode::Raster)
        return runPdfRasterReflow(input, output, opts, id, Progress::forward, &progress, log);
#if DOCUCRAFT_HAS_EPUB
    if (ext == ".epub" && opts.epubEngine == EpubEngine::Auto &&
        opts.orientation == Orientation::HorizontalLtr && opts.zhConvert == ZhConvert::None) {
        if (!session.epubHasMath.has_value()) session.epubHasMath = epubContainsMath(input);
        if (*session.epubHasMath) {
            log->log(LogLevel::Info, "epub", "math markup detected, using semantic reflow");
            opts.epubEngine = EpubEngine::Legacy;
        }
    }
    if (currentJobCancelled()) return INK_ERR_CANCELLED;
#endif
    if (ext == ".epub" && opts.epubEngine != EpubEngine::Legacy &&
        opts.orientation == Orientation::HorizontalLtr && opts.zhConvert == ZhConvert::None) {
        auto status = runEpubMupdfPipeline(input, output, opts, id, Progress::forward,
                                            &progress, log, session);
        if (status != INK_ERR_PARSE || currentJobCancelled()) return status;
        log->log(LogLevel::Warn, "pipeline", "mupdf epub engine failed; falling back to legacy parser");
    }
    return runTextPipeline(input, output, opts, id, Progress::forward, &progress, log, session);
#else
    return INK_ERR_INVALID_OPTIONS;
#endif
}

// Existing files in the extraction directory may include translation memory.
// Install only newly generated names, with the manifest last.
ink_status_t publishSource(const fs::path& dir, const fs::path& output) {
    static std::mutex mutex;
    std::vector<fs::path> names;
    for (const auto& item : fs::directory_iterator(dir))
        if (item.path().filename() != "source.json") names.push_back(item.path().filename());
    names.push_back("source.json");
    std::lock_guard<std::mutex> guard(mutex);
    std::error_code ec;
    size_t done = 0;
    for (const auto& name : names) {
        if (currentJobCancelled()) break;
        const auto target = output / name;
        const auto targetStatus = fs::symlink_status(target, ec);
        if (ec && ec != std::errc::no_such_file_or_directory) break;
        if (fs::exists(targetStatus)) {
            if (!fs::is_regular_file(targetStatus)) break;
            fs::rename(target, dir / (name.string() + ".previous"), ec);
            if (ec) break;
        }
        fs::rename(dir / name, target, ec);
        if (ec) {
            fs::rename(dir / (name.string() + ".previous"), target, ec);
            break;
        }
        ++done;
    }
    if (done == names.size()) return INK_OK;
    while (done) {
        const auto& name = names[--done];
        fs::remove(output / name, ec);
        fs::rename(dir / (name.string() + ".previous"), output / name, ec);
    }
    return currentJobCancelled() ? INK_ERR_CANCELLED : INK_ERR_WRITE_OUTPUT;
}
}  // namespace

ink_status_t runPipeline(const fs::path& input, const fs::path& output,
                         const Options& options, const char* jobId,
                         ink_progress_cb cb, void* userdata, Logger* log) try {
    CancelScope scope(jobId);
    if (currentJobCancelled()) return INK_ERR_CANCELLED;
    NullLogger silent;
    if (!log) log = &silent;
    if (output.filename().empty() || output.filename() == "." || output.filename() == "..")
        return INK_ERR_WRITE_OUTPUT;
    StagingArea files, images;
    if (!files.create(output.parent_path())) return INK_ERR_WRITE_OUTPUT;
    const auto staged = files.dir / output.filename();
    auto& cache = SessionCache::instance();
    auto session = cache.checkout(input, options);
    Progress progress{cb, userdata};
    if (cache.reuse(session, staged, log)) {
        for (auto stage : {INK_STAGE_PARSE, INK_STAGE_LAYOUT, INK_STAGE_RENDER, INK_STAGE_PACKAGE})
            Progress::forward(jobId, stage, 100, &progress);
    } else {
        if (currentJobCancelled()) return INK_ERR_CANCELLED;
        Options opts = options;
        if (!opts.pageImageDir.empty()) {
            std::error_code ec;
            auto parent = fs::u8path(opts.pageImageDir);
            fs::create_directories(parent, ec);
            if (!ec && images.create(parent)) {
                opts.pageImageDir = images.dir.u8string();
                opts.pageImageOutput = output.u8string();
            } else {
                log->log(LogLevel::Warn, "pipeline", "cannot create page image directory");
                opts.pageImageDir.clear();
            }
        }
        auto status = route(input, staged, opts, jobId, progress, log, session);
        if (currentJobCancelled()) return INK_ERR_CANCELLED;
        if (status != INK_OK) return status;
    }
    const auto status = cache.publish(std::move(session), staged, output, options.keepSession);
    if (status != INK_OK) return status;
    // Page dumps are optional. A failed dump cannot invalidate a delivered PDF.
    if (!images.dir.empty()) {
        std::error_code ec;
        fs::directory_iterator it(images.dir, ec);
        if (!ec && it != fs::directory_iterator{})
            fs::rename(it->path(), images.dir.parent_path() / it->path().filename(), ec);
        if (ec) log->log(LogLevel::Warn, "pipeline", "page image publication failed");
    }
    emit(cb, userdata, jobId, INK_STAGE_DONE, 100);
    return INK_OK;
} catch (const fs::filesystem_error&) {
    return INK_ERR_WRITE_OUTPUT;
} catch (const std::exception&) {
    return INK_ERR_INTERNAL;
}

ink_status_t runExtract(const fs::path& input, const fs::path& outDir,
                        const Options& opts, const char* jobId,
                        ink_progress_cb cb, void* userdata, Logger* log) try {
    CancelScope scope(jobId);
    if (currentJobCancelled()) return INK_ERR_CANCELLED;
    NullLogger silent;
    if (!log) log = &silent;
    StagingArea files;
    fs::create_directories(outDir);
    if (!files.create(outDir)) return INK_ERR_WRITE_OUTPUT;
    Progress progress{cb, userdata};
    auto status = extractSource(input, files.dir, opts, jobId, Progress::forward, &progress, log);
    if (currentJobCancelled()) return INK_ERR_CANCELLED;
    if (status != INK_OK) return status;
    status = publishSource(files.dir, outDir);
    if (status == INK_OK) emit(cb, userdata, jobId, INK_STAGE_DONE, 100);
    return status;
} catch (const fs::filesystem_error&) {
    return INK_ERR_WRITE_OUTPUT;
} catch (const std::exception&) {
    return INK_ERR_INTERNAL;
}
}  // namespace docucraft
