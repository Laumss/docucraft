#include "docucraft/api.h"
#include "encode/jpeg.h"
#include "util/cancel.h"
#include "ocr/pdf_ocr.h"
#include "pdf/streaming_pdf_writer.h"
#include "util/thread_pool.h"
#include "util/zip_reader.h"
#include "util/zip_writer.h"

#include <cassert>
#include <chrono>
#include <filesystem>
#include <fstream>
#include <future>
#include <iterator>
#include <string>
#include <nlohmann/json.hpp>
#ifdef __linux__
#include <csignal>
#include <sys/resource.h>
#endif

namespace fs = std::filesystem;
using namespace docucraft;

namespace {
std::string contents(const fs::path& path) {
    std::ifstream in(path, std::ios::binary);
    assert(in);
    return {std::istreambuf_iterator<char>(in), {}};
}

struct Fixture {
    fs::path dir = fs::temp_directory_path() /
        ("docucraft-cancel-" + std::to_string(std::chrono::steady_clock::now().time_since_epoch().count()));
    fs::path input = dir / "story.txt";
    fs::path output = dir / "book.pdf";
    fs::path font = dir / "body.cff";
    nlohmann::json opts;
    Fixture() {
        assert(fs::create_directory(dir));
        std::ofstream text(input);
        for (int i = 0; i < 60; ++i)
            text << "Coastal field notes from August " << i + 1 << ".\n\n";
        writeFont("Helvetica");
        opts = {{"fontPath", font.u8string()}, {"pageWidth", 480}, {"pageHeight", 640},
                {"preset", "publish"}, {"fontSize", 20}, {"threadCount", 2}, {"drawRuling", false}};
    }
    ~Fixture() { fs::remove_all(dir); }

    void writeFont(const char* name) const {
        fz_context* ctx = fz_new_context(nullptr, nullptr, 0);
        assert(ctx);
        int length = 0;
        const auto* bytes = fz_lookup_base14_font(ctx, name, &length);
        assert(bytes && length > 0);
        std::ofstream(font, std::ios::binary).write(reinterpret_cast<const char*>(bytes), length);
        fz_drop_context(ctx);
    }

    ink_status_t convert(const char* id, ink_progress_cb progress = nullptr, void* data = nullptr,
                         ink_log_cb log = nullptr, void* logData = nullptr) const {
        return ink_convert(input.u8string().c_str(), output.u8string().c_str(), opts.dump().c_str(),
                           id, progress, data, log, logData);
    }
};

void workerThreadSeesCancel() {
    Fixture f;
    ThreadPool pool(1);
    auto progress = [](const char* id, int stage, int percent, void* data) {
        if (stage != INK_STAGE_PARSE || percent != 0) return;
        auto& pool = *static_cast<ThreadPool*>(data);
        std::promise<void> ready, resume;
        auto result = pool.submit([&] {
            ready.set_value();
            resume.get_future().wait();
            return currentJobCancelled();
        });
        ready.get_future().wait();
        ink_cancel(id);
        resume.set_value();
        assert(result.get());
        assert(currentJobCancelled());
    };
    assert(f.convert("worker", progress, &pool) == INK_ERR_CANCELLED);
    assert(!jobCancelled("worker"));
    assert(!pool.submit(currentJobCancelled).get());
}

void cancelRemovesPartialOutput() {
    Fixture f;
    auto stop = [](const char* id, int stage, int percent, void*) {
        if (stage == INK_STAGE_RENDER && percent > 0) ink_cancel(id);
    };
    const auto images = f.dir / "pages";
    fs::create_directory(images);
    f.opts["pageImageDir"] = images.u8string();
    assert(f.convert("render", stop) == INK_ERR_CANCELLED);
    assert(!fs::exists(f.output));
    std::ofstream(f.output) << "previous";
    auto package = [](const char* id, int stage, int percent, void*) {
        if (stage == INK_STAGE_PACKAGE && percent == 100) ink_cancel(id);
    };
    assert(f.convert("package", package) == INK_ERR_CANCELLED);
    assert(contents(f.output) == "previous");
    assert(fs::is_empty(images));
    fs::remove(images);
    f.opts.erase("pageImageDir");
    auto late = [](const char* id, int stage, int, void* data) {
        if (stage == INK_STAGE_DONE) {
            assert(contents(static_cast<Fixture*>(data)->output).find("%PDF") == 0);
            ink_cancel(id);
        }
    };
    assert(f.convert("delivered", late, &f) == INK_OK);
    auto delivered = contents(f.output);
    assert(f.convert("cache-copy", package) == INK_ERR_CANCELLED);
    assert(delivered == contents(f.output));
    assert(std::distance(fs::directory_iterator(f.dir), fs::directory_iterator{}) == 3);

    std::ofstream(f.dir / "source.json") << "old";
    std::ofstream(f.dir / "memory.json") << "saved";
    auto parsed = [](const char* id, int stage, int percent, void*) {
        if (stage == INK_STAGE_PARSE && percent == 100) ink_cancel(id);
    };
    assert(ink_extract(f.input.u8string().c_str(), "{}", f.dir.u8string().c_str(), "extract",
                       parsed, nullptr, nullptr, nullptr) == INK_ERR_CANCELLED);
    assert(contents(f.dir / "source.json") == "old");
    assert(contents(f.dir / "memory.json") == "saved");
}

void cancelDoesNotPolluteSessionCache() {
    Fixture f;
    assert(f.convert("initial") == INK_OK);
    std::string original = contents(f.output);
    auto other = f.dir / "other.pdf";
    f.output = other;
    auto stop = [](const char* id, int stage, int, void* data) {
        if (stage == *static_cast<int*>(data)) ink_cancel(id);
    };
    for (int stage : {INK_STAGE_PARSE, INK_STAGE_LAYOUT, INK_STAGE_RENDER}) {
        f.opts["sourceIdentity"] = "different";
        assert(f.convert("cancel", stop, &stage) == INK_ERR_CANCELLED);
        f.opts.erase("sourceIdentity");
        bool hit = false;
        auto log = [](int, const char*, const char* msg, void* flag) {
            if (std::string(msg).find("reused previous output") != std::string::npos)
                *static_cast<bool*>(flag) = true;
        };
        assert(f.convert("retry", nullptr, nullptr, log, &hit) == INK_OK);
        assert(hit && contents(other) == original);
    }
}

void isolatedConversionsLeaveSessionIntact() {
    Fixture f;
    assert(f.convert("cached") == INK_OK);
    const auto original = contents(f.output);
    auto output = f.output;
    f.output = f.dir / "one-off.pdf";
    f.opts["fontSize"] = 28;
    f.opts["keepSession"] = true;
    assert(f.convert("isolated") == INK_OK);
    assert(contents(f.output) != original);
    std::vector<uint8_t> bitmap(480 * 640);
    auto json = f.opts.dump();
    assert(ink_preview_text(json.c_str(), "ja", 480, 640, bitmap.data(), 480) == INK_OK);
    assert(ink_preview_pdf_tone(json.c_str(), 480, 640, bitmap.data(), 480) == INK_OK);
    int pages = 0;
    assert(ink_preview_comic(json.c_str(), 0, 480, 640, bitmap.data(), 480, &pages) == INK_OK);
    f.opts.erase("keepSession");
    f.opts["fontSize"] = 20;
    bool reused = false;
    auto log = [](int, const char*, const char* msg, void* flag) {
        if (std::string(msg).find("reused previous output") != std::string::npos)
            *static_cast<bool*>(flag) = true;
    };
    assert(f.convert("reused", nullptr, nullptr, log, &reused) == INK_OK);
    assert(reused && contents(f.output) == original);

    // An externally replaced file is no longer a usable cache entry.
    std::ofstream(f.output) << "unrelated";
    f.output = output;
    assert(f.convert("rebuild") == INK_OK);
    assert(contents(f.output).find("%PDF") == 0);
}

std::vector<uint8_t> solidJpeg(uint8_t gray) {
    std::vector<uint8_t> jpeg;
    assert(encodeJpegGray({64, 64, std::vector<uint8_t>(64 * 64, gray)}, 80, &jpeg));
    return jpeg;
}

void resourceChangesInvalidateSession() {
    Fixture f;
    f.opts["sourceIdentity"] = "unchanged-story";
    auto render = [&] {
        assert(f.convert("resources") == INK_OK);
        fz_context* ctx = fz_new_context(nullptr, nullptr, 0);
        assert(ctx);
        fz_register_document_handlers(ctx);
        auto* doc = fz_open_document(ctx, f.output.u8string().c_str());
        auto* pix = fz_new_pixmap_from_page_number(ctx, doc, 0, fz_identity, fz_device_gray(ctx), 0);
        std::vector<uint8_t> pixels(pix->samples, pix->samples + pix->h * pix->stride);
        fz_drop_pixmap(ctx, pix);
        fz_drop_document(ctx, doc);
        fz_drop_context(ctx);
        return pixels;
    };
    const auto regular = render();
    const auto stamp = fs::last_write_time(f.font);
    f.writeFont("Courier");
    fs::last_write_time(f.font, stamp);
    assert(render() != regular);

    // Changing contrast bypasses output reuse but still allows layout reuse.
    f.writeFont("Helvetica");
    f.opts["contrastBoost"] = 0.5;
    const auto rebuilt = render();
    f.opts["keepSession"] = true;
    assert(render() == rebuilt);
    f.opts.erase("keepSession");

    const auto background = f.dir / "paper.jpg";
    f.opts["backgroundPath"] = background.u8string();
    auto setBackground = [&](uint8_t gray) {
        const auto jpeg = solidJpeg(gray);
        std::ofstream(background, std::ios::binary).write(reinterpret_cast<const char*>(jpeg.data()), jpeg.size());
    };
    setBackground(64);
    const auto dark = render();
    const auto before = fs::last_write_time(background);
    setBackground(192);
    fs::last_write_time(background, before + std::chrono::seconds(5));
    const auto light = render();
    assert(dark.front() < light.front() && light.front() < rebuilt.front());
    assert(fs::remove(background));
    assert(render() == rebuilt);

    const auto previous = contents(f.output);
    assert(fs::remove(f.font));
    assert(f.convert("missing-font") == INK_ERR_RENDER);
    assert(contents(f.output) == previous);
}

#ifdef __linux__
void checkFailedWrite(const Fixture& f, rlim_t maxSize) {
    std::ofstream(f.output) << "previous";
    struct rlimit limit{};
    assert(getrlimit(RLIMIT_FSIZE, &limit) == 0);
    auto reduced = limit;
    reduced.rlim_cur = maxSize;
    const auto handler = std::signal(SIGXFSZ, SIG_IGN);
    assert(handler != SIG_ERR && setrlimit(RLIMIT_FSIZE, &reduced) == 0);
    bool done = false;
    auto progress = [](const char*, int stage, int, void* data) {
        if (stage == INK_STAGE_DONE) *static_cast<bool*>(data) = true;
    };
    const auto result = f.convert("short-write", progress, &done);
    assert(setrlimit(RLIMIT_FSIZE, &limit) == 0);
    std::signal(SIGXFSZ, handler);
    assert(result == INK_ERR_WRITE_OUTPUT);
    assert(!done);
    assert(contents(f.output) == "previous");
}

void failedRasterFinalizationPreservesOutput() {
    Fixture f;
    // Fail during raster PDF finalization, after all pages have been rendered.
    assert(f.convert("raster-source") == INK_OK);
    f.input = f.output;
    f.output = f.dir / "raster.pdf";
    f.opts["pdfMode"] = "raster";
    f.opts["keepSession"] = true;
    assert(f.convert("raster-measure") == INK_OK);
    checkFailedWrite(f, fs::file_size(f.output) - 1);
}

void failedWriteDoesNotReplaceExistingFile() {
    Fixture f;
    checkFailedWrite(f, 128);

#ifdef DOCUCRAFT_HAS_COMIC
    f.input = f.dir / "source.cbz";
    f.output = f.dir / "target.cbz";
    f.opts["comicMode"] = true;
    const auto jpeg = solidJpeg(128);
    ZipWriter source;
    assert(source.open(f.input));
    assert(source.addEntry("0001.jpg", jpeg.data(), jpeg.size()));
    assert(source.close());
    checkFailedWrite(f, 128);
    // A complete local entry with a truncated central directory is still a failure.
    checkFailedWrite(f, fs::file_size(f.input) - 1);
    auto previous = contents(f.output);
    f.opts["comicResizeW"] = 16385;
    f.opts["comicResizeH"] = 1;
    assert(f.convert("oversize") == INK_ERR_INVALID_OPTIONS);
    f.opts["comicResizeW"] = 8192;
    f.opts["comicResizeH"] = 8193;
    assert(f.convert("over-budget") == INK_ERR_INVALID_OPTIONS);
    f.opts.erase("comicResizeW");
    f.opts.erase("comicResizeH");
    f.opts["ditherAlgo"] = 1;
    f.opts["ditherLevels"] = 257;
    assert(f.convert("oversized-palette") == INK_ERR_INVALID_OPTIONS);
    f.opts.erase("ditherAlgo");
    f.opts.erase("ditherLevels");
    assert(contents(f.output) == previous);
    assert(f.convert("comic-retry") == INK_OK);
    ZipReader retry;
    std::vector<uint8_t> page;
    assert(retry.open(f.output) && retry.read("0001.jpg", &page) && page == jpeg);
#endif
}
#endif

void concurrentCancellationIsIsolated() {
    Fixture f;
    std::promise<void> started, resume;
    struct Sync { std::promise<void>& started; std::promise<void>& resume; } sync{started, resume};
    auto wait = [](const char*, int stage, int percent, void* p) {
        if (stage != INK_STAGE_RENDER || percent != 0) return;
        auto& s = *static_cast<Sync*>(p);
        s.started.set_value();
        s.resume.get_future().wait();
    };
    auto first = std::async(std::launch::async, [&] { return f.convert("first", wait, &sync); });
    started.get_future().wait();
    ink_cancel("first");
    assert(f.convert("other") == INK_OK);
    auto bytes = contents(f.output);
    resume.set_value();
    assert(first.get() == INK_ERR_CANCELLED);
    assert(contents(f.output) == bytes && bytes.find("%PDF") == 0);
}
#ifdef DOCUCRAFT_HAS_OCR
void reflowUsesCompletedOcrAfterCancellation() {
    Fixture f;
    const auto images = f.dir / "pages";
    f.opts["pageImageDir"] = images.u8string();
    assert(f.convert("source-pages") == INK_OK);
    f.opts.erase("pageImageDir");
    f.input = f.dir / "scans.pdf";
    StreamingPdfWriter scans(f.input, 480, 640);
    assert(scans.open());
    const auto dir = fs::directory_iterator(images)->path();
    for (auto name : {"p0001.jpg", "p0002.jpg"}) {
        const auto jpeg = contents(dir / name);
        assert(scans.addJpegPage(reinterpret_cast<const uint8_t*>(jpeg.data()), jpeg.size()) >= 0);
    }
    assert(scans.close());
    f.opts["pdfMode"] = "reflow";
    f.opts["ocrCacheDir"] = (f.dir / "ocr").u8string();
    auto hasText = [&] {
        int count = 0;
        ink_free(ink_pdf_text_boxes(f.output.u8string().c_str(), 0, &count));
        return count > 0;
    };
    assert(f.convert("before-ocr") == INK_OK && !hasText());
    f.opts["pdfOcr"] = true;
    auto stop = [](const char* id, int stage, int, void*) {
        if (stage == INK_STAGE_PARSE) ink_cancel(id);
    };
    assert(f.convert("cancel-after-ocr", stop) == INK_ERR_CANCELLED);
    assert(!hasText());
    f.opts["pdfOcr"] = false;
    assert(f.convert("after-ocr") == INK_OK);
    assert(hasText());

    // Both caches contain one recognized page, but only one covers the first scan.
    PdfOcrRequest req;
    req.compute = true;
    req.identity = pdfSourceIdentity(f.input, {});
    for (int page : {0, 1}) {
        req.pages = {page};
        req.cacheDir = f.dir / ("partial-" + std::to_string(page));
        PdfOcrText pages;
        assert(preparePdfOcr(f.input, req, nullptr, &pages));
        assert(pages.size() == 1 && !pages.at(page).lines.empty());
        f.opts["ocrCacheDir"] = req.cacheDir.u8string();
        assert(f.convert("one-page-recognized") == INK_OK);
        assert(hasText() == (page == 0));
    }
}

void ocrCancelStopsMidPage() {
    Fixture f;
    assert(f.convert("source") == INK_OK);
    PdfOcrRequest req;
    req.compute = req.ignoreText = true;
    req.threads = 2;
    req.identity = "coast";
    req.cacheDir = f.dir / "ocr";
    req.pages = {0};
    PdfOcrText pages;
    assert(preparePdfOcr(f.output, req, nullptr, &pages));
    assert(pages.size() == 1 && pages.at(0).lines.size() > 4);
    auto cache = fs::directory_iterator(req.cacheDir)->path();
    const std::string complete = contents(cache);
    req.pages = {1};
    for (int stop : {0, 4}) {
        req.jobId = stop ? "batch" : "detected";
        CancelScope scope(req.jobId);
        std::vector<int> batches;
        req.lineProgress = [&](int page, int firstLine) {
            assert(page == 1);
            batches.push_back(firstLine);
            if (firstLine == stop) ink_cancel(req.jobId);
        };
        pages.clear();
        assert(!preparePdfOcr(f.output, req, nullptr, &pages));
        assert(batches == (stop ? std::vector<int>{0, 4} : std::vector<int>{0}));
        assert(contents(cache) == complete);
        assert(pages.size() == 1 && pages.count(0));
    }
    req.jobId = nullptr;
    req.lineProgress = nullptr;
    assert(preparePdfOcr(f.output, req, nullptr, &pages));
    assert(pages.size() == 2 && !pages.at(1).lines.empty());
}
#endif
}  // namespace

int main() {
    workerThreadSeesCancel();
    cancelRemovesPartialOutput();
    cancelDoesNotPolluteSessionCache();
    concurrentCancellationIsIsolated();
    isolatedConversionsLeaveSessionIntact();
    resourceChangesInvalidateSession();
#ifdef __linux__
    failedWriteDoesNotReplaceExistingFile();
    failedRasterFinalizationPreservesOutput();
#endif
#ifdef DOCUCRAFT_HAS_OCR
    reflowUsesCompletedOcrAfterCancellation();
    ocrCancelStopsMidPage();
#endif
}
