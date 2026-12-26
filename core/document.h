#ifndef DOCUCRAFT_DOCUMENT_H_
#define DOCUCRAFT_DOCUMENT_H_

#include <cstdint>
#include <string>
#include <vector>

#include "layout/line_box.h"   // HeadingAnchor

namespace docucraft {

enum class InlineKind : uint8_t {
    Text,
    Emphasis,
    Strong,
    Code,
    Superscript, // LaTeX ^{...}: 0.72em with raised baseline
    Subscript,   // LaTeX _{...}: 0.72em with lowered baseline
    Ruby,        // <rt> reading/annotation; legacy layout renders at 0.55em
    LineBreak,
};

struct InlineRun {
    InlineKind kind = InlineKind::Text;
    std::string text;          // UTF-8; empty for LineBreak
    int32_t sourceByteOffset = 0;
    // Inline font-family override (e.g. <span class="cute">). Unset values
    // inherit the containing Block's cssFontRole/cssFamilyKey.
    int8_t cssFontRole = -1;
    char cssFamilyKey[24] = {};
    // Body-relative em multiplier (resolved). Negative = inherit the block.
    float cssFontSizeEm = -1.0f;
    // EPUB anchor target for link runs. Empty means ordinary text.
    std::string linkTarget;
    // The first shaped run retains the exact expression. Subsequent
    // superscript, subscript, etc. pieces must not be serialized twice.
    std::string mathSource;
    bool mathContinuation = false;
    // Assigned by the horizontal layout for a small icon in a text line.
    int inlineImageIndex = -1;
    float inlineImageAspect = 1.f;
};

enum class BlockKind : uint8_t {
    Paragraph,
    Heading,
    UnorderedItem,
    OrderedItem,
    CodeBlock,
    MathBlock,
    ThematicBreak,
    PageBreak,
    Blockquote,
    Image,
    Table,
};

struct TableCell {
    std::vector<InlineRun> runs;
    int colspan = 1;
    int rowspan = 1;
    bool isHeader = false;
};

struct TableRow {
    std::vector<TableCell> cells;
};

struct ImageData {
    std::vector<uint8_t> rawBytes;
    int width = 0;
    int height = 0;
    std::string altText;
    // Formula artwork may have an exact source expression. Never infer
    // text from a generic figure caption or a fragmented glyph stream.
    bool formula = false;
    std::string formulaText;
};

struct Block {
    BlockKind kind = BlockKind::Paragraph;
    int level = 0;             // Heading: 1..6 ; OrderedItem: number
    int listDepth = 0;
    int quoteDepth = 0;        // nesting level for Blockquote
    int imageIndex = -1;       // index into Document::images for Image blocks
    // Image blocks only: this image was the entire content of its source
    // document (a cover or full-page plate). It gets a page to itself and is
    // scaled to fill it — including upscaling past 100% — rather than being
    // placed at its intrinsic size in the text flow.
    bool imageFullPage = false;
    // Image blocks only: the picture sat inside running text (text siblings
    // or a CSS float), e.g. a small logo or icon. It flows with the text at
    // its own size instead of being laid out as a stand-alone figure.
    bool imageInline = false;
    bool inlineWithPrevious = false;
    bool inlineWithNext = false;
    std::vector<InlineRun> runs;
    std::vector<TableRow> rows; // populated when kind == Table
    // Table blocks of bilingual input: the translated table, laid out below
    // the source table. Empty = no translation.
    std::vector<TableRow> rowsDst;
    // Bilingual input: blocks with the same non-zero pairId form a pair,
    // pairSide 0 = source (left column), 1 = translation (right column).
    // -1 = full-width block (images, code, rules).
    uint32_t pairId = 0;
    int8_t   pairSide = -1;

    // CSS-derived overrides (EPUB input). Negative = unset → layout falls
    // back to the global Options value. All lengths in em of the base font.
    float cssLineHeightMul  = -1.0f;  // Line-height multiplier
    float cssMarginTopEm    = -1.0f;  // Spacing before the block
    float cssMarginBottomEm = -1.0f;  // Spacing after the block
    float cssTextIndentEm   = -1.0f;  // First-line indent; 0 = explicit "no indent"
    int8_t cssFontRole      = -1;     // parser/font_alias.h FontRole
    char cssFamilyKey[24]   = {};     // normalized first font-family name
    float cssFontSizeEm     = -1.0f;  // body-relative em; headingScale if unset
    int8_t cssTextAlign     = -1;     // -1 unset, 0 start/justify, 1 center, 2 end
    // Shaded note box (EPUB element with a light CSS background, e.g.
    // Gutenberg's .mynote). Consecutive blocks with the same non-zero id
    // share one gray box; boxGray is its fill.
    uint32_t boxId          = 0;
    uint8_t  boxGray        = 0;
    // EPUB element ids (id="", <a name="">) that start in this block, so TOC
    // entries with a #fragment resolve to the right page.
    std::vector<std::string> anchorIds;
    // Legacy EPUB source spine item. Used to place parsed EPUB nav entries
    // onto the first generated page of their target chapter.
    int sourceSpineIndex = -1;
    std::string sourcePath;
};

struct EmbeddedFontData {
    std::vector<uint8_t> bytes;
    std::vector<std::string> familyKeys; // normalized aliases for this file
    std::string sourcePath;               // in-zip path, for diagnostics/dedup
    bool bold = false;
    bool italic = false;                  // only italic faces declared it
};

struct Document {
    std::string title;
    std::string author;
    std::vector<Block> blocks;
    std::vector<ImageData> images;
    // Legacy EPUB only: up to kMaxEmbeddedFonts font binaries extracted from
    // the archive. Pipeline opens these with FontFace::openFromMemory().
    std::vector<EmbeddedFontData> embeddedFonts;

    // CSS body margin+padding (EPUB input), added on top of the user page
    // margins by the pipeline. In em of the base font; order T/R/B/L.
    bool  hasCssPageMargin = false;
    float cssPageMarginEm[4] = {0, 0, 0, 0};

    // Bookmarks imported from source document (PDF). Page indices refer to
    // source pages (which map 1:1 to output pages when PageBreaks are
    // preserved by the layout engine).
    std::vector<HeadingAnchor> importedOutline;

    struct EpubTocEntry {
        std::string title;
        int level = 1;
        std::string targetPath;
        std::string fragment;
        int sourceSpineIndex = -1;
    };
    std::vector<EpubTocEntry> epubToc;
    // The ordinal distinguishes repeated links (often a parent and its first child).
    std::string epubTarget(size_t i) const {
        const auto& e = epubToc[i];
        return std::to_string(i) + ":" + e.targetPath + "#" + e.fragment;
    }
};

}  // namespace docucraft

#endif  // DOCUCRAFT_DOCUMENT_H_
