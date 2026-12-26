#include "pdf/raster_reflow.h"

#include <cstdio>
#include <cstring>
#include <string_view>
#include <vector>

using namespace docucraft;

namespace {
struct Region {
    int ink = 0;
    int base = 0;
    int strips = 0;
};

struct Trace : Logger {
    std::vector<Region> regions;
    void log(LogLevel level, const char* tag, const char* message) override {
        if (level == LogLevel::Error) std::fprintf(stderr, "%s: %s\n", tag, message);
        if (std::strcmp(tag, "pdf-reflow")) return;
        const std::string_view line(message);
        if (line.find(" sourcePt=") != line.npos) regions.emplace_back();
        if (regions.empty()) return;
        if (line.find("stage=render-region ") != line.npos) ++regions.back().ink;
        if (line.find("stage=render-region-base ") != line.npos) ++regions.back().base;
        if (line.find("stage=render-strip ") != line.npos) ++regions.back().strips;
    }
};
}

int main(int argc, char** argv) {
    if (argc != 5) return 2;
    Options opts;
    opts.pageWidth = 640;
    opts.pageHeight = 840;
    opts.marginTop = opts.marginBottom = opts.marginLeft = opts.marginRight = 20;
    opts.pdfHeaderCutPercent = opts.pdfFooterCutPercent = 0;
    opts.pdfLineHeight = 1.5;
    opts.pdfFillTone = 0.2;
    // A cancellation delivered by the last progress callback must still
    // prevent publication, even when all render workers already finished.
    auto cancel = [](const char* job, int stage, int, void* data) {
        if (stage == INK_STAGE_PACKAGE) ink_cancel(job);
        if (stage == INK_STAGE_DONE) *static_cast<bool*>(data) = true;
    };
    bool done = false;
    const auto stopped = ink_convert(argv[1], argv[2], argv[4],
                              "cancel-package", cancel, &done, nullptr, nullptr);
    if (stopped != INK_ERR_CANCELLED || done || std::filesystem::exists(argv[2])) {
        std::fprintf(stderr, "cancel during packaging: status=%d done=%d output=%d\n",
                     stopped, done, std::filesystem::exists(argv[2]));
        return 1;
    }
    for (bool cache : {true, false}) {
        Trace trace;
        const auto status = cache
            ? runPdfRasterReflow(argv[1], argv[2], opts, "region-test", nullptr, nullptr, &trace)
            : runPdfRasterReflow(argv[1], argv[3], opts, "strip-test", nullptr, nullptr, &trace, 0);
        if (status != INK_OK || trace.regions.size() != 2) {
            std::fprintf(stderr, "reflow status=%d regions=%zu\n", status, trace.regions.size());
            return 1;
        }
        for (const auto& region : trace.regions) {
            std::printf("cache=%d ink=%d base=%d strips=%d\n",
                        cache, region.ink, region.base, region.strips);
            if (region.ink != int(cache) || region.base != int(cache) || region.strips < 2)
                return 1;
        }
    }
}
