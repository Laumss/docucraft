#pragma once

#include <algorithm>
#include <vector>

namespace docucraft {

inline int findPdfTextLineGap(const std::vector<int>& rowInk, int width) {
    const int low = width / 100;
    const int high = width / 20;
    struct Gap { int y0, y1; };
    std::vector<Gap> gaps;
    bool lineAbove = false;
    const int rows = (int)rowInk.size();
    for (int y = 0; y < rows;) {
        if (rowInk[y] > low) { lineAbove = lineAbove || rowInk[y] >= high; ++y; continue; }
        const int start = y;
        while (y < rows && rowInk[y] <= low) ++y;
        if (lineAbove) gaps.push_back({start, y});
        lineAbove = false;
    }
    if (gaps.size() < 3) return -1;
    std::vector<int> heights;
    for (const auto& gap : gaps) heights.push_back(gap.y1 - gap.y0);
    std::nth_element(heights.begin(), heights.begin() + heights.size() / 2, heights.end());
    const int usual = heights[heights.size() / 2];
    const int tallest = std::max(usual * 3, usual + 8);
    const int clean = std::max(2, width / 500);
    const Gap* chosen = nullptr;
    int chosenInk = 0;
    for (auto it = gaps.rbegin(); it != gaps.rend(); ++it) {
        if (it->y1 - it->y0 > tallest) continue;
        const int ink = *std::min_element(rowInk.begin() + it->y0, rowInk.begin() + it->y1);
        if (!chosen) { chosen = &*it; chosenInk = ink; }
        if (ink <= clean) { chosen = &*it; chosenInk = ink; break; }
    }
    if (!chosen) return -1;
    std::vector<int> least;
    for (int y = chosen->y0; y < chosen->y1; ++y)
        if (rowInk[y] == chosenInk) least.push_back(y);
    return least[least.size() / 2];
}

}
