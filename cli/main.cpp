#include "cli_args.h"
#include "font_discovery.h"

#include "docucraft/api.h"
#include "render/preview_request.h"
#include <nlohmann/json.hpp>
extern "C" {
#include <mupdf/fitz/crypt.h>
}
#include "util/cancel.h"
#include "util/staging_area.h"
#if DOCUCRAFT_HAS_PRINT
#include "print/print_layout.h"
#endif

#include <atomic>
#include <chrono>
#include <csignal>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <stdexcept>
#include <string>
#include <thread>
#include <vector>

#ifdef _WIN32
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <shellapi.h>
#endif

namespace {
using namespace cli;
namespace fs = std::filesystem;

const char* stageName(int s) {
    switch (s) {
        case INK_STAGE_PARSE:   return "parse";
        case INK_STAGE_LAYOUT:  return "layout";
        case INK_STAGE_RENDER:  return "render";
        case INK_STAGE_PACKAGE: return "package";
        case INK_STAGE_DONE:    return "done";
        case INK_STAGE_OCR:     return "ocr";
    }
    return "?";
}

void onProgress(const char* jobId, int stage, int percent, void*) {
    std::fprintf(stderr, "[%s] %s %d%%\n", jobId, stageName(stage), percent);
}

void onLog(int level, const char* tag, const char* msg, void*) {
    const char* lvl = "I";
    switch (level) {
        case 0: lvl = "D"; break;
        case 1: lvl = "I"; break;
        case 2: lvl = "W"; break;
        case 3: lvl = "E"; break;
    }
    std::fprintf(stderr, "  [%s/%s] %s\n", lvl, tag ? tag : "?", msg ? msg : "");
}

// ink_cancel takes a mutex. The signal handler can only set a lock-free flag.
std::atomic<bool> interrupted{false};
static_assert(std::atomic<bool>::is_always_lock_free);
void interrupt(int) { interrupted.store(true, std::memory_order_relaxed); }

class Cancellation {
    std::atomic<bool> stop_{false};
    std::thread watcher_;
#ifdef _WIN32
    HANDLE event_ = nullptr;
#endif
    bool requested() const {
#ifdef _WIN32
        if (event_ && WaitForSingleObject(event_, 0) == WAIT_OBJECT_0) return true;
#endif
        return interrupted.load(std::memory_order_relaxed);
    }
public:
    explicit Cancellation(const Args& a) {
#ifdef _WIN32
        if (!a.cancelEvent.empty()) {
            event_ = OpenEventW(SYNCHRONIZE, FALSE, fs::u8path(a.cancelEvent).c_str());
            if (!event_) throw std::runtime_error("cannot open cancellation event");
        }
#endif
        std::signal(SIGINT, interrupt);
        if (requested()) ink_cancel(a.jobId.c_str());
        watcher_ = std::thread([this, id = a.jobId] {
            while (!stop_) {
                if (requested()) {
                    ink_cancel(id.c_str());
                    return;
                }
                std::this_thread::sleep_for(std::chrono::milliseconds(10));
            }
        });
    }
    ~Cancellation() {
        stop_ = true;
        watcher_.join();
#ifdef _WIN32
        if (event_) CloseHandle(event_);
#endif
    }
};

ink_status_t preview(const Args& a, const fs::path& path) {
    const int width = a.pageWidth, height = a.pageHeight;
    int fitted[2] = {width, height};
    std::vector<uint8_t> gray(static_cast<size_t>(width) * height);
    const auto options = buildOptionsJson(a);
    ink_status_t rc;
    if (a.preview == Preview::Text) {
        rc = ink_preview_text(options.c_str(), a.locale.c_str(), width, height, gray.data(), width);
    } else if (a.preview == Preview::Pdf) {
        rc = ink_preview_pdf_tone(options.c_str(), width, height, gray.data(), width);
    } else if (a.preview == Preview::Document) {
        if (a.input.empty()) return INK_ERR_INVALID_OPTIONS;
        char* rawOutline = nullptr;
        rc = ink_preview_outline(a.input.c_str(), options.c_str(), a.jobId.c_str(), &rawOutline);
        if (rc != INK_OK) return rc;
        int unitCount = 0;
        bool rasterSheets = false;
        if (rawOutline) {
            auto parsed = nlohmann::json::parse(rawOutline, nullptr, false);
            std::free(rawOutline);
            if (parsed.is_object() && parsed.contains("units") && parsed["units"].is_array()) {
                unitCount = static_cast<int>(parsed["units"].size());
                rasterSheets = parsed.value("pagesPerUnit", 1) == 2;
            }
        }
        int totalPages = 0;
        bool rendered = false;
        int target = std::max(0, a.pageIndex);
        std::vector<uint8_t> scratch(static_cast<size_t>(width) * height);
        // A raster sheet has one output page. Return the exact paper bounds
        // rather than encoding the preview buffer's letterboxing in the PGM.
        if (rasterSheets && unitCount > 0) {
            int subCount = 0;
            rc = docucraft::previewPage(a.input.c_str(), options.c_str(), a.jobId.c_str(),
                std::min(target, unitCount - 1), 0, width, height, gray.data(), width, &subCount, nullptr, fitted);
            if (rc != INK_OK) return rc;
            totalPages = unitCount;
            rendered = true;
        }
        for (int u = 0; !rasterSheets && u < unitCount; ++u) {
            int subCount = 0;
            rc = ink_preview_page(a.input.c_str(), options.c_str(), a.jobId.c_str(),
                                  u, 0, width, height, scratch.data(), width, &subCount);
            if (rc != INK_OK) return rc;
            int step = std::max(1, subCount);
            if (!rendered && target < totalPages + step) {
                int subIdx = target - totalPages;
                if (subIdx == 0) {
                    gray.swap(scratch);
                } else {
                    rc = ink_preview_page(a.input.c_str(), options.c_str(), a.jobId.c_str(),
                                          u, subIdx, width, height, gray.data(), width, &subCount);
                    if (rc != INK_OK) return rc;
                }
                rendered = true;
            }
            totalPages += step;
        }
        if (!rendered && unitCount > 0) {
            int lastSub = 0;
            rc = ink_preview_page(a.input.c_str(), options.c_str(), a.jobId.c_str(),
                                  unitCount - 1, 0, width, height, gray.data(), width, &lastSub);
            if (rc != INK_OK) return rc;
        }
        std::fprintf(stderr, "sample pages: %d\n", std::max(1, totalPages));
    } else {
        int pages = 0;
        rc = ink_preview_comic(options.c_str(), a.pageIndex, width, height, gray.data(), width, &pages);
        std::fprintf(stderr, "sample pages: %d\n", pages);
    }
    if (rc != INK_OK) return rc;
    std::ofstream out(path, std::ios::binary);
    out << "P5\n" << fitted[0] << ' ' << fitted[1] << "\n255\n";
    const int x = (width - fitted[0]) / 2, y = (height - fitted[1]) / 2;
    for (int row = 0; row < fitted[1]; ++row)
        out.write(reinterpret_cast<const char*>(gray.data() + (size_t)(y + row) * width + x), fitted[0]);
    out.close();
    return out ? INK_OK : INK_ERR_WRITE_OUTPUT;
}

int printSheets(const Args& a, const fs::path& path) {
#if DOCUCRAFT_HAS_PRINT
    namespace print = docucraft::print;
    print::PrintOptions options;
    if (!print::parsePaper(a.paper, &options.paper) ||
        !print::parseLayout(a.printLayout, &options.layout)) {
        std::fprintf(stderr, "invalid paper or layout: %s %s\n", a.paper.c_str(), a.printLayout.c_str());
        return 2;
    }
    options.dpi = a.printDpi > 0 ? a.printDpi : 300;
    options.jpegQuality = a.quality;
    options.progress = [](int pct) { std::fprintf(stderr, "PROGRESS stage=2 percent=%d\n", pct); };
    const auto src = fs::u8path(a.input);
    auto files = fs::is_directory(src) ? print::collectImages(src) : std::vector<fs::path>{src};
    std::string error;
    if (!print::buildPrintPdf(files, options, path, &error)) {
        if (docucraft::currentJobCancelled()) return INK_ERR_CANCELLED;
        std::fprintf(stderr, "print layout failed: %s\n", error.c_str());
        return 1;
    }
    return 0;
#else
    std::fprintf(stderr, "print mode disabled in this build\n");
    return 2;
#endif
}

// Conversion and source extraction stage their own files in core. These
// separate entry points also publish only after success and the last check.
int publish(const Args& a) {
    const fs::path target = fs::u8path(a.output);
    const auto name = target.filename();
    docucraft::StagingArea stage;
    if (name.empty() || name == "." || name == ".." || !stage.create(target.parent_path()))
        return INK_ERR_WRITE_OUTPUT;
    const auto path = stage.dir / name;
    int rc;
    if (a.printMode) rc = printSheets(a, path);
    else if (a.preview != Preview::None) rc = preview(a, path);
    else rc = ink_export_pdf_annotations(a.input.c_str(), path.u8string().c_str(),
        a.annotationPacket.c_str(), a.annotationAuthor.c_str(), static_cast<float>(a.markerOpacity),
        onLog, nullptr);
    if (docucraft::currentJobCancelled()) return INK_ERR_CANCELLED;
    if (rc != 0) return rc;
    std::error_code ec;
    fs::rename(path, target, ec);
    if (ec) return INK_ERR_WRITE_OUTPUT;
    if (a.printMode) std::fprintf(stderr, "PROGRESS stage=4 percent=100\n");
    return 0;
}

// Companion uploads have a new path on each attempt. Never trust a device
// path as an OCR cache key. Hash the bytes actually received on this PC.
ink_status_t identifyUpload(Args& a) {
    std::ifstream input(fs::u8path(a.input), std::ios::binary);
    if (!input) return INK_ERR_OPEN_INPUT;
    fz_sha256 state;
    fz_sha256_init(&state);
    unsigned char buffer[65536];
    while (input) {
        if (docucraft::currentJobCancelled()) return INK_ERR_CANCELLED;
        input.read(reinterpret_cast<char*>(buffer), sizeof(buffer));
        fz_sha256_update(&state, buffer, static_cast<size_t>(input.gcount()));
    }
    if (!input.eof() || input.bad()) return INK_ERR_OPEN_INPUT;
    unsigned char digest[32];
    fz_sha256_final(&state, digest);
    static constexpr char digit[] = "0123456789abcdef";
    for (unsigned char b : digest) {
        a.sourceIdentity += digit[b >> 4];
        a.sourceIdentity += digit[b & 15];
    }
    return INK_OK;
}

int execute(Args& a) {
    const auto id = a.jobId.c_str();
    docucraft::CancelScope job(id);
    Cancellation cancel(a);
    if (docucraft::currentJobCancelled()) return INK_ERR_CANCELLED;
    if (a.detectMode) {
        int comic = 0;
        const auto rc = ink_detect_mobi_mode(a.input.c_str(), id, &comic);
        if (rc == INK_OK) std::puts(comic ? "comic" : "text");
        return rc;
    }
    resolveFonts(a);
    if (a.printMode || a.preview != Preview::None || !a.annotationPacket.empty()) return publish(a);
    if (a.ocrByContent && (a.pdfOcr || a.pdfMode == "reflow" || !a.extractDir.empty())) {
        const auto status = identifyUpload(a);
        if (status != INK_OK) return status;
    }
    const auto opts = buildOptionsJson(a);
    if (!a.extractDir.empty())
        return ink_extract(a.input.c_str(), opts.c_str(), a.extractDir.c_str(), id,
                           onProgress, nullptr, onLog, nullptr);
    return ink_convert(a.input.c_str(), a.output.c_str(), opts.c_str(), id,
                       onProgress, nullptr, onLog, nullptr);
}
}  // namespace

int main(int argc, char** argv) try {
#ifdef _WIN32
    // The default MinGW argv conversion uses the system code page.
    auto wide = CommandLineToArgvW(GetCommandLineW(), &argc);
    if (!wide) return 2;
    std::vector<std::string> utf8;
    std::vector<char*> pointers;
    for (int i = 0; i < argc; ++i) utf8.push_back(fs::path(wide[i]).u8string());
    LocalFree(wide);
    for (auto& arg : utf8) pointers.push_back(arg.data());
    pointers.push_back(nullptr);
    argv = pointers.data();
#endif
    const std::string first = argc > 1 ? argv[1] : "";
    if (argc == 2 && first == "--version") {
        std::printf("docucraft-cli %s\n", ink_version());
        return 0;
    }
    if (argc == 2 && (first == "-h" || first == "--help")) {
        usage(stdout);
        return 0;
    }
    if (argc <= 3 && (first == "--list-fonts" || first == "--list-fonts-gdi"))
        return listFonts(argc == 3 ? argv[2] : "", first == "--list-fonts-gdi");
    Args args;
    if (!parseArgs(argc, argv, &args)) {
        usage(stderr);
        return 2;
    }
    std::fprintf(stderr, "docucraft-cli %s\ninput:  %s\noutput: %s\n", ink_version(),
                 args.input.c_str(), args.output.c_str());
    const int status = execute(args);
    if (status) std::fprintf(stderr, "%s failed: %d\n", args.extractDir.empty() ? "convert" : "extract", status);
    return status;
} catch (const std::exception& ex) {
    std::fprintf(stderr, "docucraft-cli: %s\n", ex.what());
    return INK_ERR_INTERNAL;
}
