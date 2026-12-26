#include "preset_resolve.h"

#include <algorithm>
#include <cmath>

#include "include/docucraft/presets.h"

namespace docucraft {

// Faithful port of the CLI-side expansion (formerly cli/main.cpp parseArgs)
// plus the em->px paragraph-spacing conversion the CLI did when emitting JSON.
bool resolvePresetOverrides(const OptionOverrides& ov, Options* io,
                            std::string* errMsg) {
    if (!io) return false;

    // Pass 1: explicit caller values win. Current callers send u; legacy pixel
    // values retain second priority for saved jobs and older frontends.
    auto horizontal = [&](double u, int px, int fallback) {
        if (u >= 0.0) return horizontalMarginUToPx(u, io->pageWidth, io->pageHeight);
        return px >= 0 ? px : fallback;
    };
    auto vertical = [&](double u, int px, int fallback) {
        if (u >= 0.0) return verticalMarginUToPx(u, io->pageWidth, io->pageHeight);
        return px >= 0 ? px : fallback;
    };
    io->marginTop = vertical(ov.marginTopU, ov.marginTopPx, io->marginTop);
    io->marginRight = horizontal(ov.marginRightU, ov.marginRightPx, io->marginRight);
    io->marginBottom = vertical(ov.marginBottomU, ov.marginBottomPx, io->marginBottom);
    io->marginLeft = horizontal(ov.marginLeftU, ov.marginLeftPx, io->marginLeft);
    if (ov.lineHeightMul        >= 0.0) io->lineHeightMul        = ov.lineHeightMul;
    if (ov.firstLineIndentChars >= 0.0) io->firstLineIndentChars = ov.firstLineIndentChars;
    if (ov.paragraphSpacingPx   >= 0.0) io->paragraphSpacing     = ov.paragraphSpacingPx;

    // A raster spread fits the cropped source into the requested box.
    // Text presets' readability floors would swallow the entire low end of both sliders.
    const bool rasterSpread = io->preset.empty() && io->splitLandscape && io->pdfMode == PdfMode::Raster;
    const int minHorizontal = rasterSpread ? 0 : std::max(1,
        horizontalMarginUToPx(kMinHorizontalMarginU, io->pageWidth, io->pageHeight));
    const int minVertical = rasterSpread ? 0 : std::max(1,
        verticalMarginUToPx(kMinTopBottomMarginU, io->pageWidth, io->pageHeight));

    const bool explicitLeft = ov.marginLeftU >= 0.0 || ov.marginLeftPx >= 0;
    const bool explicitRight = ov.marginRightU >= 0.0 || ov.marginRightPx >= 0;
    const bool explicitTop = ov.marginTopU >= 0.0 || ov.marginTopPx >= 0;
    const bool explicitBottom = ov.marginBottomU >= 0.0 || ov.marginBottomPx >= 0;

    if (io->preset.empty()) {
        io->marginTop = std::max(minVertical, io->marginTop);
        io->marginRight = std::max(minHorizontal, io->marginRight);
        io->marginBottom = std::max(minVertical, io->marginBottom);
        io->marginLeft = std::max(minHorizontal, io->marginLeft);
        return true;
    }

    const ReadingPreset* p = findReadingPreset(io->preset.c_str());
    if (!p) {
        if (errMsg) *errMsg = "unknown preset: " + io->preset
                            + " (use note|publish|web|fresh)";
        return false;
    }

    // Pass 2: preset fills only what the caller did NOT specify.
    if (ov.lineHeightMul        < 0.0) io->lineHeightMul        = p->lineHeight;
    if (ov.firstLineIndentChars < 0.0) io->firstLineIndentChars = p->indentChars;
    if (ov.paragraphSpacingPx   < 0.0)
        io->paragraphSpacing = (double)p->paraSpacingEm * io->fontSize;  // em -> px

    auto margins = resolveReadingPresetMargins(*p, io->pageWidth, io->pageHeight);
    if (io->preset == "note") {
        // Remove the factory reservation before choosing the note side.
        margins.bottom = minVertical;
        margins.right = minHorizontal;
    }
    if (!explicitLeft) io->marginLeft = margins.left;
    if (!explicitRight) io->marginRight = margins.right;
    if (!explicitTop) io->marginTop = margins.top;
    if (!explicitBottom) io->marginBottom = margins.bottom;

    if (io->preset == "note") {
        const auto region = io->noteRegion();
        const int extent = region.stacked ? io->pageHeight : io->pageWidth;
        const int gap = (int)std::lround(extent * (io->noteGap / 100.0));
        int& inset = region.stacked ? (region.before ? io->marginTop : io->marginBottom)
                                    : (region.before ? io->marginLeft : io->marginRight);
        inset = (region.before ? region.divider : extent - region.divider) + gap;
    }

    // Every caller gets the same page-relative lower bounds.
    io->marginTop = std::max(minVertical, io->marginTop);
    io->marginRight = std::max(minHorizontal, io->marginRight);
    io->marginBottom = std::max(minVertical, io->marginBottom);
    io->marginLeft = std::max(minHorizontal, io->marginLeft);
    return true;
}

}  // namespace docucraft
