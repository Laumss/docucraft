// core/include/docucraft/presets.h
//
// Single source of truth for reading presets (typography + page margins),
// shared verbatim by the desktop CLI (cpp/cli/main.cpp) and the GUI shell
// (cpp/gui/main.cpp) so the two can never drift. Values were ported from the
// Supernote stock reader (iReader) pad100 theme assets and converted once into
// the canonical units below.
//
// Canonical units (used by every frontend — no inches or raster-pixel values):
//   lineHeight     line-height multiplier, e.g. 1.40 (1.0 == single spacing)
//   paraSpacingEm  paragraph gap, in em (multiplied by font size at layout)
//   indentChars    first-line indent, in characters/em
//   mL/mR/mT/mB    page margins in u. A portrait page is 192u x 256u;
//                  landscape swaps the axes. At 1920x2560, 1u == 10px.
//
// This header is plain data with no dependencies, so the GUI may include it
// without pulling in any conversion code (keeps the "thin shell" invariant).

#ifndef DOCUCRAFT_PRESETS_H
#define DOCUCRAFT_PRESETS_H

#include <algorithm>
#include <cmath>
#include <cstring>

namespace docucraft {

struct ReadingPreset {
    const char* name;        // CLI --preset token
    const char* displayName; // human label (English), shown in the GUI dropdown
    float lineHeight;        // multiplier
    float paraSpacingEm;     // em
    float indentChars;       // characters
    float mL, mR, mT, mB;    // logical page units (u)
};

// Ordered for the GUI dropdown: table index i == GUI presetIdx-1.
// Margins are the values the old inch-based CLI table produced at 1920x2560
// (publish L/R corrected 92 -> 102; iReader top/bottom info-bar floored at 40).
inline constexpr ReadingPreset kReadingPresets[] = {
    { "web",     "Web novel (dense)",   1.40f, 0.50f, 2.0f, 11.4f, 11.4f, 4.0f, 4.0f },
    { "publish", "Publish (book-like)", 1.80f, 1.00f, 2.0f, 10.2f, 10.2f, 4.0f, 4.0f },
    { "fresh",   "Fresh (airy)",        1.90f, 1.20f, 2.0f, 12.6f, 12.6f, 4.0f, 4.0f },
    // Note is intentionally denser than the general reading presets. Its
    // document region is still separated from handwriting below/right, but the
    // tighter leading and paragraph gap let short pages carry useful context.
    { "note",    "Note (document + notes)", 1.55f, 0.40f, 2.0f, 10.0f, 10.0f, 4.0f, 10.0f },
};
inline constexpr int kReadingPresetCount =
    (int)(sizeof(kReadingPresets) / sizeof(kReadingPresets[0]));

inline constexpr double kPortraitPageWidthU = 192.0;
inline constexpr double kPortraitPageHeightU = 256.0;
inline constexpr double kMinHorizontalMarginU = 13.4;
inline constexpr double kMinTopBottomMarginU = 12.0;

inline double pageWidthU(int pageWidth, int pageHeight) {
    return pageWidth > pageHeight ? kPortraitPageHeightU : kPortraitPageWidthU;
}

inline double pageHeightU(int pageWidth, int pageHeight) {
    return pageWidth > pageHeight ? kPortraitPageWidthU : kPortraitPageHeightU;
}

inline int horizontalMarginUToPx(double u, int pageWidth, int pageHeight) {
    return (int)std::lround(u * pageWidth / pageWidthU(pageWidth, pageHeight));
}

inline int verticalMarginUToPx(double u, int pageWidth, int pageHeight) {
    return (int)std::lround(u * pageHeight / pageHeightU(pageWidth, pageHeight));
}

inline double horizontalMarginPxToU(int px, int pageWidth, int pageHeight) {
    return px * pageWidthU(pageWidth, pageHeight) / std::max(1, pageWidth);
}

inline double verticalMarginPxToU(int px, int pageWidth, int pageHeight) {
    return px * pageHeightU(pageWidth, pageHeight) / std::max(1, pageHeight);
}

struct ResolvedPresetMargins {
    int left, right, top, bottom;
};

// Note gives the document 58% of the page and leaves 42% for handwriting. This
// noticeably improves pagination without turning the writing region into a
// narrow footer. Keep the divider calculation centralized so layout, bitmap
// alignment and every renderer agree at all output resolutions.
inline constexpr double kNoteDocumentRatio = 0.58;

inline int noteDividerPosition(int extent) {
    if (extent <= 1) return 0;
    const int position = (int)(extent * kNoteDocumentRatio + 0.5);
    return std::clamp(position, 1, extent - 1);
}

// Expand baseline preset margins for the actual output page. Note is
// direction-aware: portrait typesets above the divider; landscape typesets to
// its left.
inline ResolvedPresetMargins resolveReadingPresetMargins(
        const ReadingPreset& preset, int pageWidth, int pageHeight) {
    const int minH = std::max(1,
        horizontalMarginUToPx(kMinHorizontalMarginU, pageWidth, pageHeight));
    const int minV = std::max(1,
        verticalMarginUToPx(kMinTopBottomMarginU, pageWidth, pageHeight));
    ResolvedPresetMargins out {
        std::max(minH, horizontalMarginUToPx(preset.mL, pageWidth, pageHeight)),
        std::max(minH, horizontalMarginUToPx(preset.mR, pageWidth, pageHeight)),
        std::max(minV, verticalMarginUToPx(preset.mT, pageWidth, pageHeight)),
        std::max(minV, verticalMarginUToPx(preset.mB, pageWidth, pageHeight)),
    };
    if (std::strcmp(preset.name, "note") == 0) {
        if (pageHeight >= pageWidth)
            out.bottom = pageHeight - noteDividerPosition(pageHeight);
        else
            out.right = pageWidth - noteDividerPosition(pageWidth);
    }
    return out;
}

inline const ReadingPreset* findReadingPreset(const char* name) {
    if (!name) return nullptr;
    for (int i = 0; i < kReadingPresetCount; ++i)
        if (std::strcmp(name, kReadingPresets[i].name) == 0)
            return &kReadingPresets[i];
    return nullptr;
}

} // namespace docucraft

#endif // DOCUCRAFT_PRESETS_H
