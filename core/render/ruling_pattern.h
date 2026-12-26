#ifndef DOCUCRAFT_RENDER_RULING_PATTERN_H_
#define DOCUCRAFT_RENDER_RULING_PATTERN_H_

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdint>

namespace docucraft {

// Centre a whole number of marks inside the available row width.
inline void paintRulingPattern(uint8_t* pixels, int width, int height,
                              int left, int right, int y, int dot, int gap,
                              uint8_t gray, bool roundDots, bool dashed) {
    if (!pixels || width <= 0 || height <= 0 || dot <= 0 || gap < 0) return;
    left = std::max(0, left);
    right = std::min(width, right);
    const int markW = dashed ? dot * 3 + 1 : dot;
    const int markH = dashed ? std::max(1, (int)std::lround(dot * 0.55f)) : dot;
    if (right - left < markW || y < 0 || y + markH > height) return;
    const int count = (right - left + gap) / (markW + gap);
    const int used = count * markW + (count - 1) * gap;
    const int startX = left + (right - left - used) / 2;
    // Keep the corners of even a small 3 px dot clear.
    const float radius = markH * 0.5f - (dashed ? 0.f : 0.15f);
    const float cy = (markH - 1) * 0.5f;
    for (int i = 0; i < count; ++i) {
        const int x = startX + i * (markW + gap);
        for (int dy = 0; dy < markH; ++dy) {
            for (int dx = 0; dx < markW; ++dx) {
                if (roundDots) {
                    const float cx = std::clamp((float)dx, cy, markW - 1 - cy);
                    const float ox = dx - cx, oy = dy - cy;
                    if (ox * ox + oy * oy > radius * radius) continue;
                }
                auto& pixel = pixels[(std::size_t)(y + dy) * width + x + dx];
                pixel = std::min(pixel, gray);
            }
        }
    }
}

// Both layout engines use the same light, widely spaced dots. Scale with
// the baseline distance and centre the marks in the gap between text rows.
inline void paintDottedRuling(uint8_t* pixels, int width, int height, int left, int right,
                              int centreY, float step) {
    const int diameter = std::clamp((int)std::lround(step * 0.05f), 3, 7);
    const int gap = std::max(9, (int)std::lround(step * 0.18f));
    paintRulingPattern(pixels, width, height, left, right, centreY - diameter / 2,
                       diameter, gap, 204, true, false);
}

}  // namespace docucraft
#endif
