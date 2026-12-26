#ifndef DOCUCRAFT_LAYOUT_GEOMETRY_H_
#define DOCUCRAFT_LAYOUT_GEOMETRY_H_

#include "../options.h"

namespace docucraft {

struct PageGeometry {
    int width;
    int height;
    int marginTop;
    int marginRight;
    int marginBottom;
    int marginLeft;

    int contentWidth()  const { return width  - marginLeft - marginRight; }
    int contentHeight() const { return height - marginTop  - marginBottom; }
};

inline PageGeometry geometryFromOptions(const Options& o) {
    return PageGeometry{
        o.pageWidth, o.pageHeight,
        o.marginTop, o.marginRight, o.marginBottom, o.marginLeft
    };
}

// Intrinsic image pixels are authored as CSS px for a ~720px-wide reader
// viewport. Reading systems scale them by the device pixel ratio (crengine:
// render DPI / 96; browsers: DPR) before clamping to the content box, so a
// 400px portrait is not a thumbnail on a 1404px e-ink page. Clamped to
// [1, 3]: never shrink below intrinsic size, never blow up tiny icons.
inline float imageDeviceScale(const PageGeometry& g) {
    float s = (float)g.width / 720.0f;
    if (s < 1.0f) s = 1.0f;
    if (s > 3.0f) s = 3.0f;
    return s;
}

// Fit an intrinsic (w, h) image into a box: scale up to `deviceScale`, then
// shrink as needed so both dimensions fit. Returns the scale factor.
inline float fitImageScale(float w, float h, float boxW, float boxH,
                           float deviceScale) {
    if (w <= 0 || h <= 0) return 0.0f;
    float s = deviceScale;
    if (w * s > boxW) s = boxW / w;
    if (h * s > boxH) s = boxH / h;
    return s > 0 ? s : 0.0f;
}

}  // namespace docucraft

#endif
