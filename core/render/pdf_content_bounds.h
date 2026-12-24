#pragma once

#include <algorithm>
#include <cstdint>
#include <utility>
#include <vector>

namespace docucraft {
struct PdfContentBounds { int left, top, right, bottom; };

inline int detectPdfPaperLevel(const uint8_t* pixels, int w, int top, int bottom) {
    int histogram[256]{};
    int samples = 0;
    for (int y = top; y < bottom; ++y) for (int x = 0; x < w; ++x) {
        if (x < 2 || x >= w - 2 || y < top + 2 || y >= bottom - 2) {
            ++histogram[pixels[(size_t)y * w + x]];
            ++samples;
        }
    }
    int cumulative = 0;
    for (int i = 0; i < 256; ++i) {
        cumulative += histogram[i];
        if (cumulative >= (samples * 9 + 9) / 10) return i;
    }
    return 255;
}

inline PdfContentBounds detectPdfContentBounds(const uint8_t* pixels, int w, int h,
                                                int top, int bottom) {
    if (!pixels || w <= 0 || h <= 0) return {0, 0, 0, 0};
    top = std::clamp(top, 0, h - 1);
    bottom = std::clamp(bottom, top + 1, h);
    const PdfContentBounds body{0, top, w, bottom};
    const int paper = detectPdfPaperLevel(pixels, w, top, bottom);
    if (paper < 160) return body;
    const int threshold = paper - 12;
    std::vector<uint8_t> seen((size_t)w * h, 0);
    std::vector<size_t> queue;
    PdfContentBounds result{w, bottom, 0, top};
    for (int y = top; y < bottom; ++y) for (int x = 0; x < w; ++x) {
        const size_t start = (size_t)y * w + x;
        if (seen[start] || pixels[start] >= threshold) continue;
        queue.clear(); queue.push_back(start); seen[start] = 1;
        PdfContentBounds component{x, y, x + 1, y + 1};
        for (size_t n = 0; n < queue.size(); ++n) {
            const int cy = (int)(queue[n] / w), cx = (int)(queue[n] % w);
            component.left = std::min(component.left, cx);
            component.right = std::max(component.right, cx + 1);
            component.top = std::min(component.top, cy);
            component.bottom = std::max(component.bottom, cy + 1);
            for (int dy = -1; dy <= 1; ++dy) for (int dx = -1; dx <= 1; ++dx) {
                const int nx = cx + dx, ny = cy + dy;
                if (nx < 0 || nx >= w || ny < top || ny >= bottom) continue;
                const size_t next = (size_t)ny * w + nx;
                if (!seen[next] && pixels[next] < threshold) {
                    seen[next] = 1; queue.push_back(next);
                }
            }
        }
        if (queue.size() < 3) continue;
        result.left = std::min(result.left, component.left);
        result.right = std::max(result.right, component.right);
        result.top = std::min(result.top, component.top);
        result.bottom = std::max(result.bottom, component.bottom);
    }
    if (result.right <= result.left || result.bottom <= result.top) return body;
    return {std::max(0, result.left - 1), std::max(top, result.top - 1),
            std::min(w, result.right + 1), std::min(bottom, result.bottom + 1)};
}

struct PdfVerticalRule { int x0, x1; };

struct PdfRuleContact {
    std::vector<std::pair<int, int>> lines;
    bool otherInk = false;
};

inline PdfRuleContact pdfRuleContact(const uint8_t* pixels, int w, int top, int bottom,
                                     int threshold, PdfVerticalRule rule, bool leftSide) {
    PdfRuleContact contact;
    const int step = leftSide ? -1 : 1;
    const int start = leftSide ? rule.x0 - 1 : rule.x1;
    const int maxThickness = std::max(3, w * 6 / 1000);
    const int minLength = w / 5;
    auto inked = [&](const uint8_t* row, int x) { return x >= 0 && x < w && row[x] < threshold; };
    int first = -1, longest = 0;
    auto closeGroup = [&](int end) {
        if (first < 0) return;
        if (end - first <= maxThickness && longest >= minLength) contact.lines.push_back({first, end});
        else contact.otherInk = true;
        first = -1; longest = 0;
    };
    for (int y = top; y < bottom; ++y) {
        const uint8_t* row = pixels + (size_t)y * w;
        const int from = inked(row, start) ? start : inked(row, start + step) ? start + step : -1;
        if (from < 0) { closeGroup(y); continue; }
        if (first < 0) first = y;
        int length = 0;
        for (int x = from; inked(row, x); x += step) ++length;
        longest = std::max(longest, length);
    }
    closeGroup(bottom);
    return contact;
}

inline std::vector<PdfVerticalRule> findPdfVerticalRules(const uint8_t* pixels, int w,
                                                         int top, int bottom, int threshold) {
    std::vector<PdfVerticalRule> rules;
    const int rows = bottom - top;
    if (!pixels || w <= 0 || rows <= 0 || rows < w / 4) return rules;
    std::vector<int> ink(w, 0);
    for (int y = top; y < bottom; ++y) {
        const uint8_t* row = pixels + (size_t)y * w;
        for (int x = 0; x < w; ++x) ink[x] += row[x] < threshold;
    }
    const int need = (rows * 9 + 9) / 10;
    const int maxWidth = std::max(3, w * 6 / 1000);
    for (int x = 0; x < w;) {
        if (ink[x] < need) { ++x; continue; }
        const int start = x;
        while (x < w && ink[x] >= need) ++x;
        if (x - start > maxWidth) continue;
        const PdfVerticalRule rule{start, x};
        if (pdfRuleContact(pixels, w, top, bottom, threshold, rule, true).lines.size() < 2 &&
            pdfRuleContact(pixels, w, top, bottom, threshold, rule, false).lines.size() < 2)
            rules.push_back(rule);
    }
    return rules;
}

inline PdfContentBounds detectPdfContentBoundsWithoutEdgeRules(const uint8_t* pixels, int w, int h,
                                                               int top, int bottom,
                                                               int* trimmed = nullptr) {
    if (trimmed) *trimmed = 0;
    PdfContentBounds bounds = detectPdfContentBounds(pixels, w, h, top, bottom);
    if (!pixels || w <= 0 || h <= 0) return bounds;
    top = std::clamp(top, 0, h - 1);
    bottom = std::clamp(bottom, top + 1, h);
    const int paper = detectPdfPaperLevel(pixels, w, top, bottom);
    if (paper < 160) return bounds;
    const int threshold = paper - 12;
    constexpr int kMinGap = 2;
    std::vector<uint8_t> cleaned;
    for (int pass = 0; pass < 4; ++pass) {
        const uint8_t* current = cleaned.empty() ? pixels : cleaned.data();
        bool changed = false;
        for (const auto& rule : findPdfVerticalRules(current, w, bounds.top, bounds.bottom, threshold)) {
            const bool atLeft = rule.x0 - bounds.left <= 2;
            const bool atRight = bounds.right - rule.x1 <= 2;
            if (!atLeft && !atRight) continue;
            const PdfRuleContact contact = pdfRuleContact(current, w, bounds.top, bounds.bottom,
                                                          threshold, rule, atRight);
            if (contact.otherInk) continue;
            std::vector<uint8_t> trial(current, current + (size_t)w * h);
            for (const auto& line : contact.lines) {
                const int step = atRight ? -1 : 1;
                for (int y = line.first; y < line.second; ++y) {
                    uint8_t* row = trial.data() + (size_t)y * w;
                    int x = atRight ? rule.x0 - 1 : rule.x1;
                    if (x >= 0 && x < w && row[x] >= threshold) x += step;
                    for (; x >= 0 && x < w && row[x] < threshold; x += step) row[x] = 255;
                }
            }
            for (int y = top; y < bottom; ++y) for (int x = rule.x0; x < rule.x1; ++x)
                trial[(size_t)y * w + x] = 255;
            const PdfContentBounds next = detectPdfContentBounds(trial.data(), w, h, top, bottom);
            const int gap = atLeft ? next.left - rule.x1 : rule.x0 - next.right;
            if (gap < kMinGap || (next.right - next.left) * 2 < bounds.right - bounds.left) continue;
            cleaned = std::move(trial);
            bounds = next;
            if (trimmed) ++*trimmed;
            changed = true;
            break;
        }
        if (!changed) break;
    }
    return bounds;
}
}
