#ifndef DOCUCRAFT_PARSER_PDF_TABLES_H_
#define DOCUCRAFT_PARSER_PDF_TABLES_H_

extern "C" {
#include <mupdf/fitz.h>
}

#include <cstdint>
#include <map>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

namespace docucraft {

// Page evidence for PDF text reflow. A device wrapped around MuPDF's
// structured-text device sees the page once and keeps:
//   * the tagged-PDF structure path of every glyph and image. Exact when the
//     producer tagged the file (Word, InDesign, Acrobat exports); gives
//     paragraphs, headings, list items, reading order and table cells.
//   * ruling lines: axis-aligned strokes, thin filled rectangles and the
//     edges of shaded cell rectangles.
// Untagged tables are recovered only from a grid of ruling lines. Text
// alignment alone is not used: multi-column page layouts align the same way.

struct PdfRule { float x0, y0, x1, y1; };   // page space bbox of one rule

// (fz_structure, index in the parent's K array), from the top of the
// structure tree down. Elements without a standard type are skipped, as in
// MuPDF's begin_structure calls.
using PdfStructPath = std::vector<std::pair<int, int>>;

struct PdfTaggedGlyph {
    int table = -1;              // index into PdfTableEvidence::tablePaths
    // Kid indices from below the Table element down to the TD/TH; the first
    // rowDepth entries lead to the TR.
    std::vector<int> cellPath;
    int rowDepth = 0;
    bool th = false;
    fz_rect box{};
};

// Text drawn between two structure events. MuPDF opens elements when marked
// content with an MCID starts and closes the MCID's owner when it ends, but
// leaves its ancestors open. Text drawn after a begin belongs to the open
// element ("fresh"); text drawn after an end ("stale") is an artifact (page
// header, footer, decoration) or more content of an element that is still
// open (P with [MCID, Span, MCID] kids). resolvePdfStructure decides.
struct PdfTextSegment {
    bool fresh = false;
    int path = -1;               // index into PdfTableEvidence::paths
    bool assigned = false;       // stale, given to the open element
};

struct PdfGlyph {
    float x = 0, y = 0;          // origin, page space (= fz_stext_char::origin)
    int ucs = 0;
    int segment = -1;            // index into segments
    fz_rect box{};
    // Filled by resolvePdfStructure. element: index into elements, -1 for
    // artifacts and untagged text.
    int element = -1;
    bool label = false;          // inside the Lbl of a list item
};

struct PdfImageMark {
    fz_rect box{};
    int segment = -1;
    int element = -1;            // filled by resolvePdfStructure
    PdfStructPath order;         // full path it was drawn under
};

// Block-level element that owns text or images: P, H1..H6, LI, Caption,
// Figure, TD/TH, Note, ... (inline elements such as Span, Link and Formula
// fold into the block around them; Lbl and LBody into their LI).
struct PdfStructElement {
    PdfStructPath path;
    // Reading-order key: the smallest full path its content was drawn
    // under. Differs from path when inline children were folded in (a Div
    // whose text sits in a Span after its child Divs sorts after them).
    PdfStructPath order;
    int type = -1;               // fz_structure
    int listDepth = 0;           // L ancestors - 1 (list items only)
    bool inTable = false;        // below a Table element
};

struct PdfTableEvidence {
    std::vector<PdfRule> rules;
    // Bounds of curves and diagonal strokes: plot lines, arrows, diagram
    // shapes. A ruled grid holding several of them is a figure.
    std::vector<fz_rect> artwork;
    std::vector<PdfTaggedGlyph> glyphs;     // table cell glyphs (resolved)
    std::map<std::string, int> tableIds;    // structure path -> table index
    // Per table: (fz_structure, kid index) from the StructTreeRoot to the Table.
    std::vector<PdfStructPath> tablePaths;
    int structureCalls = 0;

    // Every glyph and image with the structure stack it was drawn under.
    std::vector<PdfStructPath> paths;
    std::map<PdfStructPath, int> pathIds;
    std::vector<PdfTextSegment> segments;
    std::vector<PdfGlyph> textGlyphs;
    std::vector<PdfImageMark> images;
    // Filled by resolvePdfStructure.
    std::vector<PdfStructElement> elements;
    std::map<PdfStructPath, int> elementIds;
    int artifactGlyphs = 0;      // drawn outside tagged content
    int staleAssigned = 0;       // stale segments given to an open element
    // Characters drawn in total and with render mode 3 (ignore_text): an
    // invisible layer over page images is an OCR text layer.
    int textChars = 0;
    int invisibleChars = 0;

    // Device state.
    PdfStructPath stack;         // open structure elements
    bool fresh = false;
    bool newSegment = true;
};

// MuPDF 1.24 recognises the list element as /List, while PDF names it /L,
// so list structure is skipped and list items look like siblings of the
// list. Maps /L to /List in the in-memory RoleMap (the file is untouched).
// Call once after opening the document.
void preparePdfStructure(fz_context* ctx, fz_document* doc);

// Forwards every call to target and records evidence. Drop it with
// fz_drop_device after closing; target is not dropped or closed.
fz_device* newPdfTableEvidenceDevice(fz_context* ctx, fz_device* target,
                                     PdfTableEvidence* evidence);

// After the page has run: assigns stale text to the element that owns
// further MCIDs on the page (per the ParentTree), maps every glyph and image
// to its block-level element, and fills the table cell glyphs. pageNumber is
// 0-based. Without a structure tree everything stays untagged.
void resolvePdfStructure(PdfTableEvidence* evidence, fz_context* ctx, fz_document* doc,
                         int pageNumber);

// Structure-tree order: kid indices compared top down, a parent before its
// descendants.
bool pdfStructPathLess(const PdfStructPath& a, const PdfStructPath& b);

// Finds the recorded glyph drawn at a structured-text character's origin.
class PdfGlyphLookup {
public:
    explicit PdfGlyphLookup(const PdfTableEvidence& evidence);
    // Index into evidence.textGlyphs, or -1. Ligature parts and synthetic
    // spaces have no glyph of their own.
    int find(fz_point origin, int ucs) const;
private:
    const PdfTableEvidence& ev_;
    std::unordered_map<uint64_t, std::vector<int>> grid_;
};

// Every row has one cell per grid column. A spanned cell sits in its first
// grid position with its colspan/rowspan; the positions it covers are
// placeholders, left out of the document table.
struct PdfTableCell {
    fz_rect rect{};            // page space; glyph centers inside belong here
    bool header = false;       // cell of a column-header row (tagged TH row)
    bool placeholder = false;  // covered by a span
    int colspan = 1;
    int rowspan = 1;           // in rows of PdfTable::rows
};

struct PdfTable {
    fz_rect bbox{};
    std::vector<std::vector<PdfTableCell>> rows;
    const char* source = "";   // "tagged" | "ruled"
    PdfStructPath path;        // tagged tables: the Table element
};

// Vector figures of one page (plots, diagrams): clusters of curves and
// diagonal strokes, and of seeds (ruled grids rejected as tables: the boxes
// of block diagrams), figure sized, with the axis lines and ticks touching
// them. A long curve scores 2, a short one 1, a seed 3; a cluster needs 3.
// Regions overlapping a table in exclude are dropped. Text labels are not
// included; the caller adds the lines inside.
std::vector<fz_rect> findPdfFigures(const PdfTableEvidence& evidence, fz_rect page,
                                    const std::vector<fz_rect>& seeds,
                                    const std::vector<fz_rect>& exclude, float bodySize);

// Independent, centered math. Only remove these exact lines once their
// crop renders successfully. A fragmented expression has no reliable text.
struct PdfFormulaBlock {
    fz_rect bbox = fz_empty_rect;
    std::vector<const fz_stext_line*> lines;
    std::string text;
};
std::vector<PdfFormulaBlock> findPdfFormulaBlocks(fz_context* ctx, const PdfTableEvidence& evidence,
                                                  const fz_stext_page* page,
                                                  const std::vector<fz_rect>& exclude, float bodySize);
bool pdfMathFragment(fz_context* ctx, const fz_stext_line* line);

// Tables of one page, top to bottom. Tagged tables are rebuilt from the
// structure tree of doc (all rows and cells, empty ones and ColSpan/RowSpan
// included); ruled grids overlapping a tagged table are dropped. debug
// receives a one-line summary.
std::vector<PdfTable> findPdfTables(const PdfTableEvidence& evidence, fz_rect page,
                                    fz_context* ctx, fz_document* doc,
                                    std::string* debug = nullptr);

}  // namespace docucraft

#endif
