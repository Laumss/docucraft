#include "docucraft/api.h"

#include <algorithm>
#include <cassert>
#include <numeric>
#include <set>
#include <vector>

namespace {
using Pixels = std::vector<uint8_t>;
constexpr int W = 480, H = 640;

Pixels text(const char* options, const char* locale = "zh-CN") {
    constexpr int stride = W + 9;
    Pixels rows(stride * H, 99), image;
    assert(ink_preview_text(options, locale, W, H, rows.data(), stride) == INK_OK);
    for (int y = 0; y < H; ++y) {
        auto row = rows.begin() + y * stride;
        image.insert(image.end(), row, row + W);
        assert(std::all_of(row + W, row + stride, [](uint8_t c) { return c == 99; }));
    }
    return image;
}

void horizontalAndVerticalTextRenderNonEmpty() {
    std::set<Pixels> samples;
    for (auto locale : {"zh-CN", "zh-TW", "en", "ja"}) {
        for (auto opts : {R"({"drawRuling":false})", R"({"orientation":"vertical-rtl","drawRuling":false})"}) {
            Pixels p = text(opts, locale);
            assert(std::count_if(p.begin(), p.end(), [](uint8_t v) { return v < 150; }) > 500);
            assert(samples.insert(std::move(p)).second);
        }
    }
    Pixels plain = text("{}");
    assert(plain != text(R"({"drawRuling":false})"));
    Pixels withFooter = text(R"({"footerProgress":true})");
    assert(plain != withFooter);
    // Footer draws a single-row inline progress bar + soft gray labels anchored
    // near the bottom edge (~1.2% inset), staying soft gray under high contrast
    // / stroke expansion. With a large font the sample spans multiple pages so
    // both the filled progress segment (108) and track (216) appear.
    Pixels enFooter = text(
        R"({"footerProgress":true,"fontSize":84,"contrastBoost":1.0,"strokeExpand":0.1})",
        "en");
    int footerTrackPixels = 0, footerInkPixels = 0, footerPureBlack = 0;
    for (int y = H - 24; y < H; ++y) {
        for (int x = 0; x < W; ++x) {
            const uint8_t v = enFooter[(size_t)y * W + x];
            if (v == 216) ++footerTrackPixels;
            else if (v >= 100 && v <= 160) ++footerInkPixels;
            else if (v < 40) ++footerPureBlack;
        }
    }
    assert(footerTrackPixels > 50);
    assert(footerInkPixels > 80);
    assert(footerPureBlack == 0);
    assert(plain != text(R"({"marginLeftU":24})"));
    assert(plain != text(R"({"contrastBoost":0.8})"));
    assert(plain != text(R"({"strokeExpand":0.1})"));
    assert(text(R"({"preset":"note"})") != text(R"({"preset":"publish"})"));
    assert(text(R"({"whiteText":true})").front() == 0);
}

void bilingualColumnsAndStackedDiffer() {
    assert(text(R"({"bilingual":true,"bilingualLayout":"columns"})") !=
           text(R"({"bilingual":true,"bilingualLayout":"stacked"})"));
}

Pixels tone(const char* opts) {
    Pixels pixels(W * H);
    assert(ink_preview_pdf_tone(opts, W, H, pixels.data(), W) == INK_OK);
    return pixels;
}

bool inFill(int x, int y) {
    return x >= W / 12 && x < W * 11 / 24 && y >= H / 2 && y < H * 3 / 4;
}
bool inImage(int x, int y) {
    return x >= W * 13 / 24 && x < W * 11 / 12 && y >= H / 2 && y < H * 3 / 4;
}

void checkChanges(const char* options, bool (*region)(int,int)) {
    auto a = tone("{}"), b = tone(options);
    int changed = 0;
    for (int i = 0; i < W * H; ++i) {
        if (a[i] == b[i]) continue;
        assert(region(i % W, i / W));
        ++changed;
    }
    assert(changed > 100);
}

void pdfToneFillOnlyAffectsShadedBox() {
    checkChanges(R"({"pdfFillTone":-1})", inFill);
}
void pdfToneImageContrastOnlyAffectsImageRect() {
    checkChanges(R"({"pdfImageContrast":0.85})", inImage);
    checkChanges(R"({"pdfImageContrast":-0.5})", inImage);
    const auto original = tone("{}"), lighter = tone(R"({"pdfImageContrast":-0.5})");
    for (size_t i = 0; i < original.size(); ++i) assert(lighter[i] >= original[i]);
}
void pdfToneInkSettingsLeaveBaseAlone() {
    for (auto options : {R"({"pdfStroke":0.1})", R"({"pdfGamma":3})", R"({"pdfContrast":0.5})",
                         R"({"pdfWatermarkThreshold":210})"}) {
        checkChanges(options, [](int x, int y) { return !inFill(x,y) && !inImage(x,y); });
    }
}

Pixels comic(const char* options, int page, int expected) {
    int count = -1;
    Pixels p(W * H);
    assert(ink_preview_comic(options, page, W, H, p.data(), W, &count) == INK_OK);
    assert(count == expected);
    assert(*std::min_element(p.begin(), p.end()) < 128);
    return p;
}

void comicSheetsAndTone() {
    auto cover = comic("{}", 0, 4), one = comic("{}", 1, 4);
    assert(cover != one && one != comic("{}", 2, 4));
    auto ltr = R"({"comicSpread":1})", rtl = R"({"comicSpread":2})";
    assert(comic(ltr, 0, 3) == comic(rtl, 0, 3));
    assert(comic(ltr, 2, 3) == comic("{}", 3, 4));
    auto pair = comic(ltr, 1, 3), reverse = comic(rtl, 1, 3);
    assert(pair != reverse);
    for (int i = 0; i < W * H; ++i)
        assert(pair[i] == reverse[i + (i % W < W/2 ? W/2 : -W/2)]);
    auto right = R"({"comicSplitSpread":1})", left = R"({"comicSplitSpread":2})";
    assert(comic(right, 3, 5) != comic(left, 3, 5));
    assert(comic(right, 4, 5) == comic(left, 3, 5));
    auto dark = comic(R"({"comicTone":10})", 1, 4), light = comic(R"({"comicTone":-10})", 1, 4);
    auto sum = [](const Pixels& p) { return std::accumulate(p.begin(), p.end(), 0LL); };
    assert(sum(dark) < sum(one) && sum(one) < sum(light));
    assert(one != comic(R"({"comicMarginPercent":20})", 1, 4));
    assert(comic(R"({"ditherAlgo":1,"ditherLevels":4})", 1, 4) !=
           comic(R"({"ditherAlgo":2,"ditherLevels":4})", 1, 4));
    int count;
    for (int bad : {-1, 4}) {
        assert(ink_preview_comic("{}", bad, W, H, one.data(), W, &count) == INK_ERR_INVALID_OPTIONS);
        assert(count == 4);
    }
}

void invalidBuffersAndOptions() {
    Pixels p(W * H, 99);
    assert(ink_preview_text("{", "en", W, H, p.data(), W) == INK_ERR_INVALID_OPTIONS);
    assert(ink_preview_text("{}", "en", W, H, p.data(), W - 1) == INK_ERR_INVALID_OPTIONS);
    assert(ink_preview_pdf_tone("{}", W, 0, p.data(), W) == INK_ERR_INVALID_OPTIONS);
    assert(ink_preview_comic("{}", 0, W, H, p.data(), W, nullptr) == INK_ERR_INVALID_OPTIONS);
    assert(p == Pixels(W * H, 99));
    static_assert(INK_ERR_DRM_PROTECTED == 9);
}
}  // namespace

int main() {
    horizontalAndVerticalTextRenderNonEmpty();
    bilingualColumnsAndStackedDiffer();
    pdfToneFillOnlyAffectsShadedBox();
    pdfToneImageContrastOnlyAffectsImageRect();
    pdfToneInkSettingsLeaveBaseAlone();
    comicSheetsAndTone();
    invalidBuffersAndOptions();
}
