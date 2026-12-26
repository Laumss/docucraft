#ifndef DOCUCRAFT_RENDER_PDF_COLUMNS_H_
#define DOCUCRAFT_RENDER_PDF_COLUMNS_H_

#include <cstdint>
#include <string>
#include <vector>

namespace docucraft {

// Two-column page segmentation for PDF raster reflow (papers, journals).
// Pure function over a grayscale probe raster plus optional text line boxes;
// no MuPDF dependency so it can be tested on synthetic pages.

enum class ColumnRegionKind { Full, Left, Right };

struct ColumnRect { float x0 = 0, y0 = 0, x1 = 0, y1 = 0; };

struct ColumnRegion {
    ColumnRegionKind kind = ColumnRegionKind::Full;
    ColumnRect rect;       // probe pixels, half-open
    float fitWidth = 0;    // probe pixels mapped to the full output width
};

struct ColumnDetectInput {
    const uint8_t* pixels = nullptr;  // full-page probe raster, 8-bit gray
    int width = 0;
    int height = 0;
    ColumnRect body;                  // body crop in probe pixels
    std::vector<ColumnRect> lines;    // text line boxes in probe pixels
    float pxPerPt = 1.0f;             // probe pixels per PDF point
    // Gutter found on an earlier page of the same document (probe pixels).
    // Checked first, so a page whose upper half is a full-width figure or
    // table still finds the shared gutter. Ignored when it does not hold.
    bool hasGutterHint = false;
    ColumnRect gutterHint;
};

// Returns reading-order regions: full-width bands stay whole, two-column
// bands become left column then right column. Returns an empty vector when
// no two-column band is found; the caller then keeps its single body crop.
// debug, when given, receives a one-line summary of the decision.
// gutterOut receives the gutter (probe pixels) when two columns were found.
std::vector<ColumnRegion> detectColumnRegions(const ColumnDetectInput& in,
                                              std::string* debug = nullptr,
                                              ColumnRect* gutterOut = nullptr);

const char* columnRegionKindName(ColumnRegionKind kind);

}  // namespace docucraft

#endif
