#include "encode/flate.h"
#include "pipeline/pipeline_utils.h"

#include <mupdf/fitz.h>

#include <algorithm>
#include <cstdlib>
#include <iostream>
#include <thread>

namespace {

void expect(bool ok, const char* message) {
    if (ok) return;
    std::cerr << message << '\n';
    std::exit(1);
}

void testTextWorkers() {
    docucraft::Options opts;
    const int cores = std::max(1, (int)std::thread::hardware_concurrency());
#ifdef __ANDROID__
    constexpr int cap = 4;
#else
    constexpr int cap = 8;
#endif
    expect(docucraft::renderWorkers(opts, 100) == std::min(cores, cap), "automatic text workers");
    opts.threadCount = 9;
    expect(docucraft::renderWorkers(opts, 100) == 9, "explicit worker count");
    expect(docucraft::renderWorkers(opts, 2) == 2, "limit workers to pages");
}

void testGrayPacking() {
    fz_context* ctx = fz_new_context(nullptr, nullptr, 0);
    expect(ctx != nullptr, "flate context");
    for (int width : {257, 256, 1}) {
        docucraft::Bitmap8 bitmap;
        bitmap.width = width;
        bitmap.height = 2;
        for (int i = 0; i < 2 * width; ++i)
            bitmap.pixels.push_back((uint8_t)(i < width ? i : 255 - (i - width)));
        std::vector<uint8_t> encoded;
        expect(docucraft::encodeFlateGray4(bitmap, &encoded), "encode gray samples");
        auto* raw = fz_open_memory(ctx, encoded.data(), encoded.size());
        auto* decoded = fz_open_flated(ctx, raw, 15);
        for (int y = 0; y < 2; ++y) {
            auto level = [&](int x) {
                return x < width ? (bitmap.pixels[y * width + x] * 15 + 127) / 255 : 0;
            };
            for (int x = 0; x < width; x += 2)
                expect(fz_read_byte(ctx, decoded) == (level(x) << 4 | level(x + 1)),
                       "4-bit rounding and per-row padding");
        }
        expect(fz_read_byte(ctx, decoded) == EOF, "no extra gray bytes");
        fz_drop_stream(ctx, decoded);
        fz_drop_stream(ctx, raw);
    }
    fz_drop_context(ctx);
}

void testBlockSpans() {
    using namespace docucraft;
    Options opts;
    opts.pageWidth = 30;
    opts.pageHeight = 20;
    opts.contrastBoost = 0;
    PageGlyphs page;
    page.rects = {
        {1.5f, 1.5f, 20, 16, 200, 100, 2, 5},  // rounded, fractional edges
        {-3, 7, 12, 3, 180, 0, 0, 0},          // clipped and overlapping
        {24, 2, 3, 16, 200, 80, 2, 0},        // border consumes the fill
    };
    Bitmap8 out;
    expect(PageRaster(opts, {}, nullptr).render(page, &out), "render rectangles");
    auto pixel = [&](int x, int y) { return out.pixels[y * out.width + x]; };
    expect(pixel(1, 1) == 255 && pixel(6, 1) == 100, "rounded corner and top border");
    expect(pixel(0, 8) == 180 && pixel(1, 8) == 100 && pixel(3, 8) == 180,
           "overlap keeps darker ink");
    expect(pixel(9, 8) == 200 && pixel(19, 8) == 100 && pixel(21, 8) == 255,
           "half-open bounds at pixel centres");
    expect(pixel(25, 8) == 80 && pixel(27, 8) == 255, "narrow border");
}

}  // namespace

int main() {
    testGrayPacking();
    testTextWorkers();
    testBlockSpans();
}
