// 4-bit grey Flate page images for the text pipelines.
//
// Measured on a 1920x2560 rendered text page (x86, single core): JPEG q90
// through libjpeg 9 = 942 KB / 106 ms; 4-bit Flate level 1 = 203 KB / 30 ms.
// The e-ink panel shows 16 grey levels, so nothing visible is lost on text,
// and inflate on the device is cheaper than JPEG decode. Compression goes
// through libdeflate when it is in the tree (same zlib stream, 2-3x faster
// than zlib level 1); otherwise through fz_deflate, i.e. the zlib inside
// libmupdf-third, which needs no zlib header in the prebuilt SDK trees.
#include "flate.h"

#include <cstring>
#include <limits>

#if DOCUCRAFT_HAS_LIBDEFLATE
#include <libdeflate.h>
#elif DOCUCRAFT_HAS_PDFIN
extern "C" {
#include <mupdf/fitz.h>
}
#endif

namespace docucraft {

namespace {

// Two pixels per byte, nearest of 16 levels, rows byte-aligned.
void packGray4(const Bitmap8& src, std::vector<uint8_t>* packed) {
    const int W = src.width, H = src.height;
    const size_t rowBytes = ((size_t)W + 1) / 2;
    packed->resize(rowBytes * (size_t)H);
    // The 16 levels are exactly 17 apart. Integer rounding lets the compiler
    // vectorize pairs without a shared, lazily initialized lookup table.
    auto level = [](uint8_t v) -> uint8_t {
        // 241 * 17 = 4097, so this is exactly (v + 8) / 17 for v <= 255.
        const uint16_t scaled = (uint16_t)((v + 8) * 241);
        return (uint8_t)(scaled >> 12);
    };
    for (int y = 0; y < H; ++y) {
        const uint8_t* in = src.pixels.data() + (size_t)y * W;
        uint8_t* out = packed->data() + (size_t)y * rowBytes;
        for (int i = 0; i < W / 2; ++i)
            out[i] = (uint8_t)((level(in[2 * i]) << 4) | level(in[2 * i + 1]));
        if (W & 1) out[W / 2] = (uint8_t)(level(in[W - 1]) << 4);
    }
}

#if DOCUCRAFT_HAS_LIBDEFLATE
// libdeflate levels run 1..12; 1 is the fast path and text pages are mostly
// white runs, so higher levels buy little size for a lot of time.
constexpr int kLibdeflateLevel = 1;

libdeflate_compressor* flateCompressor() {
    struct Holder {
        libdeflate_compressor* c = libdeflate_alloc_compressor(kLibdeflateLevel);
        ~Holder() { libdeflate_free_compressor(c); }
    };
    thread_local Holder holder;
    return holder.c;
}
#elif DOCUCRAFT_HAS_PDFIN
fz_context* flateContext() {
    struct Holder {
        fz_context* ctx = fz_new_context(nullptr, nullptr, FZ_STORE_DEFAULT);
        ~Holder() { if (ctx) fz_drop_context(ctx); }
    };
    thread_local Holder holder;
    return holder.ctx;
}
#endif

}  // namespace

const char* flateBackendName() {
#if DOCUCRAFT_HAS_LIBDEFLATE
    return "libdeflate";
#elif DOCUCRAFT_HAS_PDFIN
    return "mupdf-zlib";
#else
    return "none";
#endif
}

bool encodeFlateGray4(const Bitmap8& src, std::vector<uint8_t>* out) {
    if (!out || src.pixels.empty() || src.width <= 0 || src.height <= 0) return false;
    const size_t width = (size_t)src.width, height = (size_t)src.height;
    if (width > std::numeric_limits<size_t>::max() / height ||
        src.pixels.size() < width * height) return false;
    out->clear();
#if DOCUCRAFT_HAS_LIBDEFLATE || DOCUCRAFT_HAS_PDFIN
    // Every byte is overwritten, including the padding on odd-width rows.
    thread_local std::vector<uint8_t> packed;
    packGray4(src, &packed);
#endif
#if DOCUCRAFT_HAS_LIBDEFLATE
    libdeflate_compressor* c = flateCompressor();
    if (!c) return false;
    const size_t bound = libdeflate_zlib_compress_bound(c, packed.size());
    // Queued pages only need the compressed bytes, not a full worst-case buffer.
    thread_local std::vector<uint8_t> scratch;
    scratch.resize(bound);
    const size_t used = libdeflate_zlib_compress(c, packed.data(), packed.size(),
                                                 scratch.data(), bound);
    if (used == 0) return false;
    out->assign(scratch.data(), scratch.data() + used);
    return true;
#elif DOCUCRAFT_HAS_PDFIN
    fz_context* ctx = flateContext();
    if (!ctx) return false;
    bool ok = false;
    fz_try(ctx) {
        size_t bound = fz_deflate_bound(ctx, packed.size());
        out->resize(bound);
        size_t used = bound;
        fz_deflate(ctx, out->data(), &used, packed.data(), packed.size(),
                   FZ_DEFLATE_BEST_SPEED);
        out->resize(used);
        ok = used > 0;
    }
    fz_catch(ctx) {
        out->clear();
        ok = false;
    }
    return ok;
#else
    return false;
#endif
}

}  // namespace docucraft
