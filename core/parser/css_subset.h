#ifndef DOCUCRAFT_PARSER_CSS_SUBSET_H_
#define DOCUCRAFT_PARSER_CSS_SUBSET_H_

// Minimal CSS subset parser for EPUB input.
//
// Scope (deliberately tiny): we only extract the properties that map onto the
// existing layout knobs:
//   line-height            -> per-block line height multiplier
//   margin-top/bottom      -> per-block spacing, em
//   text-indent            -> per-block first-line indent, em
//   body margin + padding  -> page margins, em
//   font-family            -> semantic FontRole + normalized key
//   font-size              -> body-relative em multiplier
//   page-break-*/break-*   -> force a PageBreak (always/page/left/right/…)
//
// Selectors: tag, .class, tag.class (optionally multiple classes), joined by
// descendant / child / adjacent / general-sibling combinators. Attribute
// selectors, ids, pseudo classes and @-rules other than @media screen/all
// are skipped. Also read: text-align, font-weight, font-style, display:none,
// list-style(-type):none.
//
// All lengths are normalized to em. Unset properties are negative.

#include <string>
#include <vector>
#include <cstdint>
#include <memory>

#include "font_alias.h"

namespace docucraft {

struct CssStyle {
    // Negative = unset. Values are already sanity-clamped by the parser.
    float lineHeightMul  = -1.0f;   // line-height as a multiplier
    float marginTopEm    = -1.0f;
    float marginBottomEm = -1.0f;
    float marginLeftEm   = -1.0f;   // consumed only for body (page margin)
    float marginRightEm  = -1.0f;
    float paddingTopEm    = -1.0f;  // consumed only for body (page margin)
    float paddingBottomEm = -1.0f;
    float paddingLeftEm   = -1.0f;
    float paddingRightEm  = -1.0f;
    float textIndentEm   = -1.0f;   // 0 is a valid explicit "no indent"
    // font-size as an em multiplier of the parent (parser) or of the body
    // font (after resolveFontSize). Negative = unset.
    float fontSizeEm     = -1.0f;
    int8_t cssFloat      = -1;      // -1 unset, 0 none, 1 left, 2 right
    int8_t textAlign     = -1;      // -1 unset, 0 start/justify, 1 center, 2 end
    int8_t fontBold      = -1;      // -1 unset, 0 normal, 1 bold (>= 600)
    int8_t fontItalic    = -1;      // -1 unset, 0 normal, 1 italic/oblique
    int8_t displayNone   = -1;      // -1 unset, 0 shown, 1 display:none
    int8_t listStyleNone = -1;      // -1 unset, 0 marker, 1 list-style none
    int8_t pageBreakBefore = -1;    // -1 unset, 0 auto, 1 always
    int8_t pageBreakAfter  = -1;
    // Shaded note box from background(-color): -1 unset, 0 explicitly no
    // box (white, dark, transparent), >0 fill gray. Not inherited; only kept
    // for class selectors and pre/aside/blockquote (see addSheet).
    int16_t backgroundGray = -1;

    // font-family, reduced to a semantic role via the alias table
    // (parser/font_alias.h). FontRole::None = unset/unknown.
    FontRole fontRole = FontRole::None;

    // Normalized key (normalizeFamilyKey) of the FIRST name in font-family,
    // for matching book-embedded fonts by family/file name. Fixed buffer to
    // keep CssStyle trivially copyable; empty = unset. Truncation only costs
    // a missed embedded-font match (falls back to fontRole).
    char familyKey[24] = {};

    bool hasFamilyKey() const { return familyKey[0] != '\0'; }

    // True when any property differs from the default-constructed state.
    bool anySet() const;

    // Overlay: any property set in `over` replaces the one in *this.
    void apply(const CssStyle& over);

    // Fold a cascaded (parent-relative) font-size into a body-relative
    // multiplier. `parent` must already be resolved, or unset (-1 = 1em).
    void resolveFontSize(const CssStyle& parent);
};

// Element view for selector matching with combinators ("div p",
// "ul > li", "h1 + p", "h2 ~ p"). The EPUB parser wraps pugi nodes.
// Relative luminance 0..1 of a CSS colour (#rgb, #rrggbb, rgb(), common
// light named colours); -1 when unparsable or transparent. `chroma`, when
// given, receives max-min channel spread (0..255; 0 for neutral grays).
double cssColorLuminance(const std::string& value, double* chroma = nullptr);

// Fill gray for a `background` / `background-color` value: >0 for a light
// tint worth a shaded box, 0 for white/dark/none, -1 when no colour found.
int cssBackgroundGray(const std::string& value);

class CssNode {
 public:
    virtual ~CssNode() = default;
    virtual std::string tag() const = 0;        // local name, any case
    virtual std::string classAttr() const = 0;  // raw class="" value
    virtual std::unique_ptr<CssNode> parent() const = 0;       // null at root
    virtual std::unique_ptr<CssNode> prevSibling() const = 0;  // previous element
};

class CssSheet {
 public:
    // Parse one stylesheet and append its rules. Call order defines cascade
    // order for equal-specificity rules (later sheet wins).
    void addSheet(const std::string& css);

    // Cascade all rules matching <tag class="classAttr"> in specificity
    // order (tag < .class < tag.class; source order breaks ties).
    // Without element context, rules whose selector has a combinator are
    // skipped: applying "h1 + p" or ".toc p" to every p would be worse than
    // ignoring it.
    CssStyle match(const std::string& tag, const std::string& classAttr) const;
    // Full match: combinator selectors are checked against the element's
    // ancestors and previous siblings.
    CssStyle match(const CssNode& node) const;

    // Parse a style="" attribute value into a CssStyle (highest priority —
    // caller applies it on top of match()).
    static CssStyle parseDeclarations(const std::string& decls);

    bool empty() const { return rules_.empty(); }
    size_t ruleCount() const { return rules_.size(); }

 private:
    struct Compound {
        std::string tag;                  // empty = any tag
        std::vector<std::string> classes; // all must be present on the element
    };
    struct Rule {
        // parts.back() is the subject; combinators[i] joins parts[i] and
        // parts[i + 1]: ' ' descendant, '>' child, '+' adjacent, '~' sibling.
        std::vector<Compound> parts;
        std::vector<char> combinators;
        int specificity = 0;
        CssStyle style;
    };
    static bool compoundMatches(const Compound& c, const std::string& tagLower,
                                const std::vector<std::string>& classes);
    static bool chainMatches(const Rule& r, size_t part, const CssNode& node);
    CssStyle cascade(const std::vector<size_t>& hits) const;
    std::vector<Rule> rules_;
};

}  // namespace docucraft

#endif  // DOCUCRAFT_PARSER_CSS_SUBSET_H_
