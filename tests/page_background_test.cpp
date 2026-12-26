// compositePageBackground: the page goes on top of the background by
// multiplying, and placed illustrations stay opaque.
//
// Build: g++ -std=c++17 -I core tests/page_background_test.cpp -o /tmp/page_background_test && /tmp/page_background_test
#include <cstdint>
#include <cstdlib>
#include <iostream>
#include <vector>

#include "render/contrast_lut.h"

namespace {

void expect(bool value, const char* message) {
    if (value) return;
    std::cerr << "FAIL: " << message << '\n';
    std::exit(1);
}

void whitePageShowsBackgroundExactly() {
    const int w = 256, h = 2;
    std::vector<uint8_t> page((size_t)w * h, 255), under((size_t)w * h);
    for (int i = 0; i < w * h; ++i) under[(size_t)i] = (uint8_t)(i % 256);
    docucraft::compositePageBackground(page.data(), w, h, under.data(), {});
    expect(page == under, "white page must leave the background values unchanged");
}

void whiteBackgroundLeavesPageExactly() {
    const int w = 256, h = 2;
    std::vector<uint8_t> page((size_t)w * h), under((size_t)w * h, 255);
    for (int i = 0; i < w * h; ++i) page[(size_t)i] = (uint8_t)(i % 256);
    const std::vector<uint8_t> before = page;
    docucraft::compositePageBackground(page.data(), w, h, under.data(), {});
    expect(page == before, "white background must leave the page unchanged");
}

void blackInkStaysBlackAndGrayMultiplies() {
    uint8_t page[3] = {0, 128, 128};
    const uint8_t under[3] = {200, 128, 0};
    docucraft::compositePageBackground(page, 3, 1, under, {});
    expect(page[0] == 0, "black ink stays black on any background");
    expect(page[1] == 64, "128 over 128 multiplies to 64");
    expect(page[2] == 0, "any ink over black is black");
}

void illustrationsStayOpaque() {
    const int w = 6, h = 4;
    std::vector<uint8_t> page((size_t)w * h, 200), under((size_t)w * h, 100);
    // One rectangle fully inside, one sticking out of the page on the right and bottom.
    const std::vector<docucraft::ImageRect> images = {
        docucraft::ImageRect{1, 0, 3, 2}, docucraft::ImageRect{4, 2, 99, 99}};
    docucraft::compositePageBackground(page.data(), w, h, under.data(), images);
    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            const bool image = (x >= 1 && x < 3 && y < 2) || (x >= 4 && y >= 2);
            const uint8_t expected = image ? 200 : (uint8_t)((200 * 100 + 127) / 255);
            expect(page[(size_t)y * w + x] == expected, "only pixels outside illustrations multiply");
        }
    }
}

void emptyAndMissingInputsDoNothing() {
    uint8_t page[2] = {10, 20};
    const uint8_t under[2] = {0, 0};
    docucraft::compositePageBackground(page, 2, 1, nullptr, {});
    docucraft::compositePageBackground(nullptr, 2, 1, under, {});
    docucraft::compositePageBackground(page, 0, 0, under, {});
    expect(page[0] == 10 && page[1] == 20, "missing inputs leave the page alone");
    const std::vector<docucraft::ImageRect> outside = {docucraft::ImageRect{-9, -9, -1, -1}};
    docucraft::compositePageBackground(page, 2, 1, under, outside);
    expect(page[0] == 0 && page[1] == 0, "a rectangle outside the page protects nothing");
}

}  // namespace

int main() {
    whitePageShowsBackgroundExactly();
    whiteBackgroundLeavesPageExactly();
    blackInkStaysBlackAndGrayMultiplies();
    illustrationsStayOpaque();
    emptyAndMissingInputsDoNothing();
    std::cout << "page_background_test ok\n";
    return 0;
}
