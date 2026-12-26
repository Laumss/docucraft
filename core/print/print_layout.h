#ifndef DOCUCRAFT_PRINT_PRINT_LAYOUT_H_
#define DOCUCRAFT_PRINT_PRINT_LAYOUT_H_

#include <filesystem>
#include <functional>
#include <string>
#include <vector>

namespace docucraft {
namespace print {

// Note print layout: arrange exported note page images (PNG/JPEG) onto
// paper-sized sheets and emit a grayscale image PDF whose MediaBox is the
// real paper size in PDF points, so printers/drivers pick the right paper.
//
// Layouts:
//   Single — one note page per sheet (paper = A4/A5/A6 portrait)
//   TwoUp  — A4 landscape, two pages side by side (paper forced A4)
//   FourUp — A4 portrait, 2x2 grid (paper forced A4)

enum class Paper  { A4, A5, A6 };
enum class Layout { Single, TwoUp, FourUp };

struct PrintOptions {
    Paper  paper       = Paper::A4;
    Layout layout      = Layout::Single;
    int    dpi         = 300;   // raster resolution of composed sheets
    double marginMm    = 5.0;   // outer margin + half-gutter between cells
    int    jpegQuality = 90;
    std::function<void(int percent)> progress;
    bool   cutMarks    = true;  // light divider lines between cells (2up/4up)
};

// Compose `imagePaths` (in order) into sheets and write a PDF to `outPdf`.
// Returns true on success; on failure `err` (if non-null) holds a message.
bool buildPrintPdf(const std::vector<std::filesystem::path>& imagePaths,
                   const PrintOptions& opts,
                   const std::filesystem::path& outPdf,
                   std::string* err);

// Collect image files (*.png *.jpg *.jpeg) from a directory, sorted by name.
std::vector<std::filesystem::path> collectImages(
    const std::filesystem::path& dir);

// String helpers for CLI/GUI flag parsing. Return false on unknown value.
bool parsePaper(const std::string& s, Paper* out);
bool parseLayout(const std::string& s, Layout* out);

}  // namespace print
}  // namespace docucraft

#endif
