#include "pdf_bitmap_processor.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <vector>

namespace docucraft {
namespace {

void trimWhiteBorder(Bitmap8* bm) {
    if (!bm || bm->width < 4 || bm->height < 4) return;
    const int w = bm->width, h = bm->height;
    int x0 = w, y0 = h, x1 = -1, y1 = -1;
    for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) {
        if (bm->pixels[(size_t)y * w + x] < 245) {
            x0 = std::min(x0, x); y0 = std::min(y0, y);
            x1 = std::max(x1, x); y1 = std::max(y1, y);
        }
    }
    if (x1 < x0 || y1 < y0) return;
    // Only trim a genuine border; a page that is almost full-frame should
    // retain its native geometry. Keep a small safety margin around content.
    if (x0 < 4 && y0 < 4 && x1 >= w - 4 && y1 >= h - 4) return;
    const int pad = std::max(2, std::min(w, h) / 400);
    x0 = std::max(0, x0 - pad); y0 = std::max(0, y0 - pad);
    x1 = std::min(w - 1, x1 + pad); y1 = std::min(h - 1, y1 + pad);
    const int cw = x1 - x0 + 1, ch = y1 - y0 + 1;
    std::vector<uint8_t> src = bm->pixels;
    std::fill(bm->pixels.begin(), bm->pixels.end(), uint8_t(255));
    // Keep the page aspect ratio. A non-uniform stretch makes text visibly
    // wider/taller, especially when a scan has asymmetric white margins.
    const double scale = std::min((double)w / cw, (double)h / ch);
    const int dw = std::max(1, (int)std::lround(cw * scale));
    const int dh = std::max(1, (int)std::lround(ch * scale));
    const int ox = (w - dw) / 2, oy = (h - dh) / 2;
    for (int y = 0; y < dh; ++y) {
        const int sy = std::clamp((int)std::floor(y / scale), 0, ch - 1);
        for (int x = 0; x < dw; ++x) {
            const int sx = std::clamp((int)std::floor(x / scale), 0, cw - 1);
            bm->pixels[(size_t)(oy + y) * w + (ox + x)] =
                src[(size_t)(y0 + sy) * w + (x0 + sx)];
        }
    }
}

}  // namespace

void enhanceScan(uint8_t* pixels, int w, int h, int stride, int clarity, int clean) {
    if (!pixels || w < 1 || h < 1 || stride < w || (clarity <= 0 && clean <= 0)) return;
    const float strength = std::clamp(clarity, 0, 10) * 0.125f;
    const float cleanup = std::clamp(clean, 0, 10) * 0.1f;
    // Estimate the paper from the bright end of each tile. Interpolate the
    // estimates across tile boundaries to follow uneven lighting without seams.
    const int tile = std::clamp(w / 20, 32, 96);
    const int nx = (w + tile - 1) / tile, ny = (h + tile - 1) / tile;
    std::vector<float> paper((size_t)nx * ny, 255.f);
    if (clean > 0) {
        for (int j = 0; j < ny; ++j) for (int i = 0; i < nx; ++i) {
            int bins[256]{};
            const int x0 = i * tile, x1 = std::min(x0 + tile, w);
            const int y0 = j * tile, y1 = std::min(y0 + tile, h);
            for (int y = y0; y < y1; ++y) {
                const auto* row = pixels + (size_t)y * stride;
                for (int x = x0; x < x1; ++x) ++bins[row[x]];
            }
            int remaining = ((x1 - x0) * (y1 - y0) + 9) / 10;
            int level = 255;
            while (level > 0 && (remaining -= bins[level]) > 0) --level;
            // Dark illustration tiles are unreliable estimates of paper.
            if (level >= 170) paper[j * nx + i] = (float)std::max(190, level);
        }
    }
    // A rolling five-row box filter keeps the original neighbourhood intact
    // as rows are written back, using O(width) scratch space.
    std::vector<int> rows(5 * w), sum(w);
    auto load = [&](int slot, int y) {
        const auto* src = pixels + (size_t)std::clamp(y, 0, h - 1) * stride;
        int* saved = rows.data() + slot * w;
        int horizontal = 0;
        for (int k = -2; k <= 2; ++k) horizontal += src[std::clamp(k, 0, w - 1)];
        for (int x = 0; x < w; ++x) {
            sum[x] += horizontal - saved[x];
            saved[x] = horizontal;
            horizontal += src[std::min(w - 1, x + 3)] - src[std::max(0, x - 2)];
        }
    };
    if (clarity > 0) for (int k = 0; k < 5; ++k) load(k, k - 2);
    for (int y = 0; y < h; ++y) {
        if (clarity > 0 && y) load((y - 1) % 5, y + 2);
        auto* row = pixels + (size_t)y * stride;
        const float fy = std::max(0.f, (y + .5f) / tile - .5f);
        const int a = (int)fy, b = std::min(a + 1, ny - 1);
        for (int x = 0; x < w; ++x) {
            const float raw = row[x];
            float value = raw;
            if (clean > 0) {
                const float fx = std::max(0.f, (x + .5f) / tile - .5f);
                const int l = (int)fx, r = std::min(l + 1, nx - 1);
                auto sample = [&](int yy) {
                    const float* p = paper.data() + yy * nx;
                    return p[l] + (fx - l) * (p[r] - p[l]);
                };
                const float white = sample(a) + (fy - a) * (sample(b) - sample(a));
                const float weight = std::clamp((raw - white + 75.f) / 64.f, 0.f, 1.f);
                value += cleanup * weight * std::min(255.f - raw, 255.f - white + 10.f);
            }
            if (clarity > 0) {
                const float edge = raw - sum[x] * .04f;
                // Suppress paper noise and limit halos on the bright side.
                const float detail = std::max(0.f, std::abs(edge) - 5.f);
                value += strength * (edge < 0 ? -std::min(52.f, detail) : .3f * std::min(32.f, detail));
            }
            row[x] = (uint8_t)std::clamp((int)(value + .5f), 0, 255);
        }
    }
}

PdfBitmapOptions pdfBitmapOptions(const Options& opts) {
    PdfBitmapOptions image;
    image.trim = false;
    image.watermarkThreshold = opts.pdfWatermarkThreshold;
    image.gamma = std::max(1.5, opts.pdfGamma);
    image.contrast = opts.pdfContrast;
    image.strokeExpand = opts.pdfStroke;
    image.imageContrast = opts.pdfImageContrast <= -1.0 ? 0.0 : std::clamp(opts.pdfImageContrast, -0.5, 1.0);
    image.fillTone = std::clamp(opts.pdfFillTone, -1.0, 1.0);
    return image;
}

void buildFillToneLut(double fillTone, uint8_t (&lut)[256]) {
    fillTone = std::clamp(fillTone, -1.0, 1.0);
    const double gamma = 1.0 + 2.0 * std::max(0.0, fillTone);
    const double keep = 1.0 + std::min(0.0, fillTone);
    for (int i = 0; i < 256; ++i) {
        const double v = 1.0 - (1.0 - std::pow(i / 255.0, gamma)) * keep;
        lut[i] = (uint8_t)std::clamp((int)std::lround(v * 255.0), 0, 255);
    }
}

namespace {

// Contrast above 1 stretches around mid-gray (light gray clips to white,
// dark gray to black). Below 1 it is anchored at white: paper stays white
// and only the ink fades (0.5 turns black into mid-gray). Pivoting at
// mid-gray there would turn the paper gray (0.5 gave white = 191), which
// no other setting could undo.
//
// Levels 10..16 move the black point toward the measured paper white.
// Keep level 10 identical to the original hard curve. The white point
// sits 20 below the paper (at most 225), which keeps a gray scan's paper white.
void buildToneLut(double gamma, double contrast, uint8_t (&lut)[256], int paper = 255) {
    if (pdfForcesPureBlack(contrast)) {
        const int white = std::min(225, paper - 20);
        const int extra = (int)std::lround((std::clamp(contrast, 2.0, 2.6) - 2.0) * 40);
        const int black = white - 35 + extra;
        for (int i = 0; i < 256; ++i)
            lut[i] = (uint8_t)std::clamp((i - black) * 255 / (white - black), 0, 255);
        return;
    }
    gamma = std::clamp(gamma, 0.25, 4.0);
    contrast = std::clamp(contrast, 0.25, 4.0);
    for (int i = 0; i < 256; ++i) {
        const double g = std::pow(i / 255.0, gamma);
        const double v = contrast >= 1.0 ? (g - 0.5) * contrast + 0.5
                                         : 1.0 - (1.0 - g) * contrast;
        lut[i] = (uint8_t)std::clamp((int)std::lround(v * 255.0), 0, 255);
    }
}

// Calls emit(index, sample) once per pixel in row-major order. The sample is
// the original value, or 255 where the conservative watermark rule whitens
// it: a light pixel in a flat 3x3 neighborhood. Classification reads original
// samples from a three-row window, so emit may overwrite pixel `index`.
template <class Emit>
void scanWatermark(Bitmap8* bm, int threshold, Emit&& emit) {
    threshold = std::clamp(threshold, 128, 254);
    const int w = bm->width, h = bm->height;
    // Three original rows suffice for the neighborhood; no full-page copy.
    std::vector<uint8_t> rows((size_t)w * 3);
    for (int y = 0; y < std::min(2, h); ++y)
        std::copy_n(bm->pixels.data() + (size_t)y*w, w, rows.data() + (y%3)*w);
    for (int y = 0; y < h; ++y) {
        if (y+1 < h)
            std::copy_n(bm->pixels.data() + (size_t)(y+1)*w, w, rows.data() + ((y+1)%3)*w);
        for (int x = 0; x < w; ++x) {
            int v = rows[(y%3)*w+x];
            if (v >= threshold && y > 0 && y+1 < h && x > 0 && x+1 < w) {
                int lo = 255, hi = 0;
                for (int dy = -1; dy <= 1; ++dy) for (int dx = -1; dx <= 1; ++dx) {
                    int n = rows[((y+dy)%3)*w+x+dx];
                    lo = std::min(lo, n); hi = std::max(hi, n);
                }
                if (hi-lo <= 18) v = 255;
            }
            emit((size_t)y*w+x, v);
        }
    }
}

// Classify whitening against original samples, then apply the tone LUT once.
// Paper level of a page: the brightest band of 17 gray levels below white that
// holds a quarter of the pixels (a scan's gray paper with its noise), else 255.
// Pure white is left out because the output margins are white on every page.
int pagePaperLevel(const Bitmap8& bm) {
    int histogram[256]{};
    for (const uint8_t p : bm.pixels) ++histogram[p];
    const size_t need = bm.pixels.size() / 4;
    for (int center = 246; center >= 168; --center) {
        size_t count = 0;
        for (int i = center - 8; i <= center + 8; ++i) count += histogram[i];
        if (count >= need) return center;
    }
    return 255;
}

void applyTone(Bitmap8* bm, double gamma, double contrast, int threshold) {
    gamma = std::clamp(gamma, 0.25, 4.0);
    contrast = std::clamp(contrast, 0.25, 4.0);
    if (threshold <= 0 && gamma == 1.0 && contrast == 1.0) return;
    uint8_t lut[256];
    buildToneLut(gamma, contrast, lut, pdfForcesPureBlack(contrast) ? pagePaperLevel(*bm) : 255);
    if (threshold <= 0) {
        for (auto& p : bm->pixels) p = lut[p];
        return;
    }
    uint8_t* px = bm->pixels.data();
    scanWatermark(bm, threshold, [&](size_t i, int v) { px[i] = lut[v]; });
}

// Two-layer tone. With the page C and its base layer B (C without ink), dark
// ink composited over a background b gives c = b * r, r = the ink's
// transmission (255 where there is no ink). Every ink setting acts on r
// alone: watermark whitening (judged on the ink's own flat light areas),
// the gamma/contrast curve (which keeps 255 at 255) and stroke expansion.
// The background takes its own tone t (pictures imageContrast, everything
// else fillTone) and the page becomes t * r'. So the ink settings never
// change a pixel without ink, and the base settings never change the ink's
// darkness relative to its background. Ink lighter than its background
// (white text on a dark band) keeps its contrast against the toned base.
// A page whose base is white throughout gives the single-layer result.
void applyToneOverBase(Bitmap8* bm, const PdfBaseLayer& base,
                       const PdfBitmapOptions& o) {
    const int w = bm->width, h = bm->height;
    const size_t n = (size_t)w * h;
    uint8_t textLut[256];
    buildToneLut(o.gamma, o.contrast, textLut);
    uint8_t imageLut[256];
    buildImageContrastLut(o.imageContrast, imageLut);
    uint8_t fillLut[256];
    buildFillToneLut(o.fillTone, fillLut);
    const uint8_t* b = base.pixels->pixels.data();
    // Rows with a white base are text on paper: the single-layer result.
    std::vector<uint8_t> plain((size_t)h);
    {
        const std::vector<uint8_t> white((size_t)w, 255);
        for (int y = 0; y < h; ++y)
            plain[y] = std::memcmp(b + (size_t)y * w, white.data(), (size_t)w) == 0;
    }

    // 255 / b in 16.16 fixed point; r = c * 255 / b for c <= b.
    uint32_t recip[256];
    recip[0] = 0;
    for (int v = 1; v < 256; ++v) recip[v] = ((255u << 16) + v / 2) / v;
    Bitmap8 ink;
    ink.width = w; ink.height = h;
    ink.pixels.resize(n);
    uint8_t* c = bm->pixels.data();
    uint8_t* r = ink.pixels.data();
    for (int y = 0; y < h; ++y) {
        const size_t row = (size_t)y * w;
        if (plain[y]) { std::memcpy(r + row, c + row, (size_t)w); continue; }
        for (int x = 0; x < w; ++x) {
            const int cv = c[row + x], bv = b[row + x];
            // Lighter-than-background ink and black-on-black carry no dark ink.
            r[row + x] = (cv > bv || bv == 0) ? 255
                : (uint8_t)std::min<uint32_t>((cv * recip[bv] + 32768u) >> 16, 255);
        }
    }
    if (o.watermarkThreshold > 0)
        scanWatermark(&ink, o.watermarkThreshold, [&](size_t i, int v) { r[i] = textLut[v]; });
    else
        for (size_t i = 0; i < n; ++i) r[i] = textLut[r[i]];
    // Grow the ink alone: pictures and filled boxes keep their edges.
    if (o.strokeExpand > 0.0) applyStrokeExpand(ink, o.strokeExpand, false);
    // Background tone t: pictures take the image curve (grown by 2px like
    // applyContrastWithImageMask, for their antialiased edge), everything
    // else the fill curve. A white base stays white under either curve.
    std::vector<ImageRect> pictures;
    for (const ImageRect& p : base.images) {
        ImageRect g;
        g.x0 = std::clamp(p.x0 - 2, 0, w); g.x1 = std::clamp(p.x1 + 2, 0, w);
        g.y0 = std::clamp(p.y0 - 2, 0, h); g.y1 = std::clamp(p.y1 + 2, 0, h);
        if (g.x1 > g.x0 && g.y1 > g.y0) pictures.push_back(g);
    }
    std::vector<uint8_t> isPicture((size_t)w, 0);
    for (int y = 0; y < h; ++y) {
        const size_t row = (size_t)y * w;
        if (plain[y]) { std::memcpy(c + row, r + row, (size_t)w); continue; }
        for (const ImageRect& p : pictures)
            if (y >= p.y0 && y < p.y1) std::fill(isPicture.begin() + p.x0, isPicture.begin() + p.x1, uint8_t(1));
        for (int x = 0; x < w; ++x) {
            const int cv = c[row + x], bv = b[row + x];
            const int t = isPicture[x] ? imageLut[bv] : fillLut[bv];
            if (cv <= bv)
                c[row + x] = (uint8_t)((t * r[row + x] + 127) / 255);
            else
                c[row + x] = (uint8_t)(255 - ((255 - t) * (255 - cv) + (255 - bv) / 2) / (255 - bv));
        }
        for (const ImageRect& p : pictures)
            if (y >= p.y0 && y < p.y1) std::fill(isPicture.begin() + p.x0, isPicture.begin() + p.x1, uint8_t(0));
    }
}

}  // namespace

void processPdfBitmap(Bitmap8* bitmap, const PdfBitmapOptions& options,
                      Logger* log, const PdfBaseLayer* base) {
    if (!bitmap || bitmap->pixels.empty()) return;
    // The base layer is pixel-aligned with the untrimmed page.
    if (base && (!base->pixels || base->pixels->width != bitmap->width ||
                 base->pixels->height != bitmap->height || options.trim))
        base = nullptr;
    if (options.trim) trimWhiteBorder(bitmap);
    auto avg=[](const std::vector<uint8_t>& v){ double s=0; for(auto p:v)s+=p; return v.empty()?0:s/v.size(); };
    const double before = log ? avg(bitmap->pixels) : 0;
    if (base) {
        applyToneOverBase(bitmap, *base, options);
    } else {
        applyTone(bitmap, options.gamma, options.contrast, options.watermarkThreshold);
        // Expand after toning so whitened watermark pixels are not grown back.
        if (options.strokeExpand > 0.0)
            applyStrokeExpand(*bitmap, options.strokeExpand, false);
    }
    if (log) {
        char msg[320];
        std::snprintf(msg,sizeof(msg),"tone pixels=%zu avg=%.1f->%.1f gamma=%.2f contrast=%.2f watermark=%d stroke=%.3f base=%s images=%d imageContrast=%.2f fillTone=%.2f",
            bitmap->pixels.size(),before,avg(bitmap->pixels),options.gamma,options.contrast,options.watermarkThreshold,
            options.strokeExpand,base?"yes":"no",base?(int)base->images.size():0,options.imageContrast,options.fillTone);
        log->log(LogLevel::Info,"pdf-filter",msg);
    }
}

}  // namespace docucraft
