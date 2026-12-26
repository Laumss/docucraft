#include "html_to_doc.h"
#include "html_normalizer.h"
#include "flow_math.h"
#include "structured_math.h"
#include <pugixml.hpp>

#include <algorithm>
#include <atomic>
#include <cctype>
#include <cstring>
#include <memory>
#include <string_view>

#include "css_subset.h"
#include "epub_footnotes.h"
#include "image/image_decoder.h"
#include "util/cancel.h"
#include "util/text_join.h"

namespace docucraft {
namespace html {
std::string trim(const std::string& s) {
    size_t a = 0;
    while (a < s.size() && (s[a] == ' ' || s[a] == '\t' || s[a] == '\n' || s[a] == '\r')) ++a;
    size_t b = s.size();
    while (b > a && (s[b - 1] == ' ' || s[b - 1] == '\t' || s[b - 1] == '\n' || s[b - 1] == '\r')) --b;
    return s.substr(a, b - a);
}

using ImageSink = std::function<void(const pugi::xml_node&)>;

void collectInlines(const pugi::xml_node& node, std::vector<InlineRun>& out,
                    InlineKind activeKind = InlineKind::Text,
                    const CssSheet* sheet = nullptr,
                    const CssStyle* inherited = nullptr,
                    const ImageSink* imageSink = nullptr,
                    const std::string& activeLink = {});

// Local (namespace-prefix-stripped) element name. Some publishers write
// prefixed markup throughout ("<opf:spine>", "<html:p>"); matching the raw
// node name would miss every element in such a file.
const char* localName(const pugi::xml_node& n) {
    const char* full = n.name();
    if (!full) return "";
    const char* colon = std::strchr(full, ':');
    return colon ? colon + 1 : full;
}

bool nameEq(const pugi::xml_node& n, const char* name) {
    return std::strcmp(localName(n), name) == 0;
}

bool texScript(const pugi::xml_node& n) {
    return nameEq(n, "script") && std::string_view(n.attribute("type").value()).find("math/tex") == 0;
}

bool hasClass(const pugi::xml_node& n, std::string_view token) {
    std::string_view classes = n.attribute("class").value();
    while (!classes.empty()) {
        auto end = classes.find_first_of(" \t\n\r");
        if (classes.substr(0, end) == token) return true;
        if (end == std::string_view::npos) break;
        classes.remove_prefix(end + 1);
    }
    return false;
}

// KaTeX and MathJax may include both a presentation tree and a visual
// fallback. Read exactly one representation, preferring the source tree.
pugi::xml_node equationNode(const pugi::xml_node& n) {
    if (nameEq(n, "math") || texScript(n)) return n;
    if (hasClass(n, "katex") || hasClass(n, "katex-display") || nameEq(n, "mjx-container"))
        return n.select_node(".//*[local-name()='math']").node();
    return {};
}

bool isEquation(const pugi::xml_node& n) {
    return bool(equationNode(n));
}

bool displayMath(const pugi::xml_node& n) {
    return hasClass(n, "katex-display") || std::string_view(n.attribute("display").value()) == "block" ||
           (texScript(n) && std::string_view(n.attribute("type").value()).find("mode=display") != std::string_view::npos);
}

void appendFlowText(InlineRun run, std::vector<InlineRun>& out) {
    const auto& text = run.text;
    size_t start = 0;
    if (run.kind != InlineKind::Code) {
        for (size_t i = 0; i < text.size();) {
            if (text[i] != '$' && text[i] != '\\') { ++i; continue; }
            if (currentJobCancelled()) return;
            size_t delimiter = 0;
            const size_t end = mathEnd(text, i, &delimiter);
            if (end == std::string::npos) { i += text[i] == '\\' ? 2 : 1; continue; }
            if (start != i) {
                out.push_back(run);
                out.back().text = text.substr(start, i-start);
            }
            appendDelimitedMath(text.substr(i, end-i), delimiter, out, run.linkTarget);
            start = i = end;
        }
    }
    if (start < text.size()) {
        if (start) run.text.erase(0, start);
        out.push_back(std::move(run));
    }
}

// Tags whose text content is metadata or styling, not readable prose.
// Without this filter, an EPUB's inline <style> CSS or <script> JS would be
// treated as body text and explode the layout (each char becomes a glyph),
// causing OOM on memory-constrained devices.
bool isNonContentTag(const pugi::xml_node& n) {
    const char* nm = localName(n);
    if (!nm || !*nm) return false;
    return  std::strcmp(nm, "style") == 0
         || (std::strcmp(nm, "script") == 0 && !texScript(n))
         || std::strcmp(nm, "head") == 0
         || std::strcmp(nm, "title") == 0
         || std::strcmp(nm, "meta") == 0
         || std::strcmp(nm, "link") == 0
         || std::strcmp(nm, "object") == 0
         || std::strcmp(nm, "iframe") == 0
         || std::strcmp(nm, "noscript") == 0
         || std::strcmp(nm, "svg") == 0;
}

void applyRunStyle(InlineRun* run, const CssStyle* style) {
    if (!run || !style) return;
    run->cssFontRole = (int8_t)style->fontRole;
    std::memcpy(run->cssFamilyKey, style->familyKey,
                sizeof(run->cssFamilyKey));
    run->cssFontSizeEm = style->fontSizeEm;
}

// CSS selector context over a pugi element (see CssNode).
class PugiCssNode : public CssNode {
 public:
    explicit PugiCssNode(pugi::xml_node n) : n_(n) {}
    std::string tag() const override { return localName(n_); }
    std::string classAttr() const override { return n_.attribute("class").as_string(); }
    std::unique_ptr<CssNode> parent() const override {
        pugi::xml_node p = n_.parent();
        if (!p || p.type() != pugi::node_element) return nullptr;
        return std::make_unique<PugiCssNode>(p);
    }
    std::unique_ptr<CssNode> prevSibling() const override {
        for (pugi::xml_node s = n_.previous_sibling(); s; s = s.previous_sibling()) {
            if (s.type() == pugi::node_element) return std::make_unique<PugiCssNode>(s);
        }
        return nullptr;
    }
 private:
    pugi::xml_node n_;
};

// Element's own CSS (sheet match + inline style attribute).
CssStyle ownStyleOf(const pugi::xml_node& node, const CssSheet& sheet) {
    CssStyle own = sheet.match(PugiCssNode(node));
    const char* inl = node.attribute("style").as_string();
    if (inl && *inl) own.apply(CssSheet::parseDeclarations(inl));
    return own;
}

// Inline kind implied by CSS font-weight/font-style on top of `kind`.
InlineKind styledKind(InlineKind kind, const CssStyle& own) {
    if (kind == InlineKind::Code || kind == InlineKind::Ruby
        || kind == InlineKind::Superscript || kind == InlineKind::Subscript)
        return kind;
    if (own.fontBold == 1) return InlineKind::Strong;
    if (own.fontBold == 0 && kind == InlineKind::Strong)
        return own.fontItalic == 1 ? InlineKind::Emphasis : InlineKind::Text;
    if (own.fontItalic == 1 && kind == InlineKind::Text) return InlineKind::Emphasis;
    if (own.fontItalic == 0 && kind == InlineKind::Emphasis) return InlineKind::Text;
    return kind;
}

// <image>/<img> descendants of an inline <svg>: hand them to the sink.
void svgImagesToSink(const pugi::xml_node& svg, const ImageSink* imageSink) {
    if (!imageSink || !*imageSink) return;
    for (auto im : svg.select_nodes(".//*[local-name()='image']"))
        (*imageSink)(im.node());
}

void collectText(const pugi::xml_node& node, std::vector<InlineRun>& out,
                 InlineKind kind, const CssSheet* sheet = nullptr,
                 const CssStyle* inherited = nullptr,
                 const ImageSink* imageSink = nullptr,
                 const std::string& activeLink = {}) {
    for (auto child : node.children()) {
        if (currentJobCancelled()) return;
        if (child.type() == pugi::node_pcdata || child.type() == pugi::node_cdata) {
            std::string t = child.value();
            if (!t.empty()) {
                InlineRun run{kind, std::move(t), 0};
                applyRunStyle(&run, inherited);
                run.linkTarget = activeLink;
                appendFlowText(std::move(run), out);
            }
        } else if (child.type() == pugi::node_element) {
            if (nameEq(child, "svg")) { svgImagesToSink(child, imageSink); continue; }
            if (isNonContentTag(child)) continue;
            collectInlines(child, out, kind, sheet, inherited, imageSink,
                           activeLink);
        }
    }
}

void collectInlines(const pugi::xml_node& node, std::vector<InlineRun>& out,
                    InlineKind activeKind, const CssSheet* sheet,
                    const CssStyle* inherited, const ImageSink* imageSink,
                    const std::string& activeLink) {
    if (isEquation(node)) {
        auto tex = structuredMath(equationNode(node));
        appendMath(tex, out, "$" + tex + "$", activeLink);
        return;
    }
    if (nameEq(node, "img") || nameEq(node, "image")) {
        if (imageSink && *imageSink) (*imageSink)(node);
        return;
    }
    CssStyle effective;
    if (inherited) effective = *inherited;
    InlineKind kind = activeKind;
    if (sheet) {
        CssStyle own = ownStyleOf(node, *sheet);
        if (own.displayNone == 1) return;
        if (own.fontRole != FontRole::None || own.hasFamilyKey()) {
            effective.fontRole = own.fontRole;
            std::memcpy(effective.familyKey, own.familyKey,
                        sizeof(effective.familyKey));
        }
        if (own.fontSizeEm >= 0) {
            CssStyle sized = own;
            sized.resolveFontSize(effective);
            effective.fontSizeEm = sized.fontSizeEm;
        }
        kind = styledKind(kind, own);
    }
    if (nameEq(node, "br")) {
        InlineRun run{InlineKind::LineBreak, "", 0};
        applyRunStyle(&run, &effective);
        out.push_back(std::move(run));
        return;
    }
    if (nameEq(node, "rp")) return; // fallback parentheses for non-ruby readers
    if (nameEq(node, "rt")) {
        std::vector<InlineRun> inner;
        collectText(node, inner, InlineKind::Ruby, sheet, &effective, nullptr,
                    activeLink);
        std::string text;
        for (const auto& r : inner) text += r.text;
        text = trim(text);
        if (!text.empty()) {
            InlineRun run{InlineKind::Ruby,
                          std::string("（") + text + "）", 0};
            applyRunStyle(&run, &effective);
            out.push_back(std::move(run));
        }
        return;
    }
    if (nameEq(node, "em") || nameEq(node, "i") || nameEq(node, "cite")
        || nameEq(node, "var") || nameEq(node, "dfn")) {
        if (kind == InlineKind::Text) kind = InlineKind::Emphasis;
    } else if (nameEq(node, "strong") || nameEq(node, "b")) {
        if (kind != InlineKind::Superscript && kind != InlineKind::Subscript)
            kind = InlineKind::Strong;
    } else if (nameEq(node, "code") || nameEq(node, "kbd") || nameEq(node, "samp")
               || nameEq(node, "tt")) {
        kind = InlineKind::Code;
    } else if (nameEq(node, "sup")) {
        kind = InlineKind::Superscript;
    } else if (nameEq(node, "sub")) {
        kind = InlineKind::Subscript;
    }
    std::string link = activeLink;
    if (nameEq(node, "a")) {
        const char* href = node.attribute("href").as_string();
        if (href && *href) link = href;
        else if (node.attribute("filepos"))
            link = "#filepos-" + std::to_string(node.attribute("filepos").as_uint());
        // Footnote reference without <sup> ("<a epub:type="noteref"><span>1
        // </span></a>"): set it as a superscript, not body-size digits.
        const std::string etype = node.attribute("epub:type").as_string();
        if (etype.find("noteref") != std::string::npos && kind != InlineKind::Code)
            kind = InlineKind::Superscript;
    }
    collectText(node, out, kind, sheet, &effective, imageSink, link);
}

bool isBlockTag(const pugi::xml_node& n) {
    static const char* names[] = {
        "p", "h1", "h2", "h3", "h4", "h5", "h6",
        "ul", "ol", "li", "pre", "hr", "div", "section", "article",
        "blockquote", "header", "footer", "nav", "aside", "main",
        "figure", "figcaption", "table", "dl", "dt", "dd", "center",
        "address", "details", "summary", "hgroup", "caption", "body",
    };
    for (auto* nm : names) if (nameEq(n, nm)) return true;
    return false;
}

// Phrasing content: elements that flow inside a line. Anything else found
// directly in a container is treated as block-level.
bool isInlineTag(const pugi::xml_node& n) {
    if (isEquation(n)) return true;
    static const char* names[] = {
        "a", "span", "em", "i", "b", "strong", "code", "sup", "sub", "small",
        "big", "u", "s", "strike", "del", "ins", "mark", "abbr", "cite", "q",
        "dfn", "kbd", "samp", "var", "time", "font", "ruby", "rb", "rt", "rp",
        "rtc", "label", "bdi", "bdo", "wbr", "br", "tt", "nobr", "acronym",
    };
    for (auto* nm : names) if (nameEq(n, nm)) return true;
    return false;
}

bool hasBlockChild(const pugi::xml_node& n) {
    for (auto c : n.children()) {
        if (c.type() != pugi::node_element) continue;
        if (isInlineTag(c) || isNonContentTag(c)) continue;
        if (nameEq(c, "img") || nameEq(c, "image")) continue;
        return true;
    }
    return false;
}

// True when all runs are line-breaks or whitespace-only — i.e. the block
// would render as nothing but still cost a paragraphSpacing gap.
bool isEffectivelyEmpty(const std::vector<InlineRun>& runs) {
    for (const auto& r : runs) {
        if (r.kind == InlineKind::LineBreak) continue;
        for (char c : r.text) {
            unsigned char u = (unsigned char)c;
            if (u == ' ' || u == '\t' || u == '\n' || u == '\r') continue;
            // also skip nbsp (0xC2 0xA0) leading bytes — best-effort
            if (u == 0xC2 || u == 0xA0) continue;
            return false;
        }
    }
    return true;
}

bool isWideCp(uint32_t cp) {
    return textjoin::isWideScript(cp) || (cp >= 0x2010 && cp <= 0x2027);
}

// HTML white-space:normal over a block's runs: tabs/newlines become spaces,
// runs of spaces collapse to one, and the block is trimmed at both ends and
// around line breaks. A collapsible run that contains a source newline and
// sits between two CJK characters disappears entirely (CSS Text 3 segment
// break transformation): XHTML "第一句\n    第二句" reads 第一句第二句.
// Curly quotes and dashes count as CJK only next to a CJK character.
void collapseWhitespace(std::vector<InlineRun>& runs) {
    bool pendingSpace = false;
    bool pendingNewline = false;
    uint32_t prevCp = 0;       // last emitted non-space codepoint
    bool atLineStart = true;   // block start or right after a LineBreak
    InlineRun* spaceOwner = nullptr;  // run the pending space would join
    for (auto& run : runs) {
        if (run.kind == InlineKind::LineBreak) {
            pendingSpace = pendingNewline = false;
            atLineStart = true;
            prevCp = 0;
            continue;
        }
        std::string out;
        out.reserve(run.text.size());
        const std::string& t = run.text;
        for (size_t i = 0; i < t.size();) {
            if ((i & 4095) == 0 && currentJobCancelled()) return;
            const uint32_t cp = textjoin::decodeAt(t, i);
            size_t len = 1;
            const uint8_t c0 = (uint8_t)t[i];
            if (c0 >= 0xF0) len = 4; else if (c0 >= 0xE0) len = 3; else if (c0 >= 0xC0) len = 2;
            if (cp == ' ' || cp == '\t' || cp == '\n' || cp == '\r' || cp == '\f') {
                if (!atLineStart) {
                    if (!pendingSpace) spaceOwner = &run;
                    pendingSpace = true;
                }
                if (cp == '\n' || cp == '\r') pendingNewline = true;
                i += 1;
                continue;
            }
            if (pendingSpace) {
                // One side must be CJK proper; the other CJK or the curly
                // quote / dash / ellipsis Chinese shares with Latin. So
                // "“\n你好" joins, "ME,”\nbeautifully" keeps its space.
                const bool drop = pendingNewline
                    && ((textjoin::isWideScript(prevCp) && isWideCp(cp))
                        || (isWideCp(prevCp) && textjoin::isWideScript(cp)));
                if (!drop) {
                    // The space belongs where it appeared: in this run if it
                    // was seen here, else at the end of the earlier run.
                    if (spaceOwner == &run) out.push_back(' ');
                    else if (spaceOwner) spaceOwner->text.push_back(' ');
                }
            }
            pendingSpace = pendingNewline = false;
            spaceOwner = nullptr;
            out.append(t, i, len);
            prevCp = cp;
            atLineStart = false;
            i += len;
        }
        run.text = std::move(out);
    }
    // Trailing collapsible space at block end or before a line break was
    // never emitted (it only becomes real when followed by content).
}

std::string collapseWhitespaceText(const std::string& s) {
    std::vector<InlineRun> runs{InlineRun{InlineKind::Text, s, 0}};
    collapseWhitespace(runs);
    return runs[0].text;
}

// Merge inherited props (line-height, text-indent, text-align, font weight
// and style inherit in CSS; margins do not) into an element's own style to
// get the effective block style.
CssStyle blockStyleFrom(const CssStyle& own, const CssStyle& inh) {
    CssStyle s = own;
    if (s.lineHeightMul < 0) s.lineHeightMul = inh.lineHeightMul;
    if (s.textIndentEm  < 0) s.textIndentEm  = inh.textIndentEm;
    if (s.textAlign     < 0) s.textAlign     = inh.textAlign;
    if (s.fontBold      < 0) s.fontBold      = inh.fontBold;
    if (s.fontItalic    < 0) s.fontItalic    = inh.fontItalic;
    if (s.listStyleNone < 0) s.listStyleNone = inh.listStyleNone;
    if (s.fontRole == FontRole::None && !s.hasFamilyKey()) {
        s.fontRole = inh.fontRole;
        std::memcpy(s.familyKey, inh.familyKey, sizeof(s.familyKey));
    }
    s.resolveFontSize(inh);
    return s;
}

void emitImage(const pugi::xml_node& node, Document* out, const HtmlToDocContext& ctx,
               int quoteDepth, bool fullPage, bool inlineImage);
bool imageIsInline(const pugi::xml_node& node, const CssStyle& style);

void emitPageBreak(Document* out) {
    if (!out || (!out->blocks.empty() && out->blocks.back().kind == BlockKind::PageBreak))
        return;
    Block b;
    b.kind = BlockKind::PageBreak;
    out->blocks.push_back(std::move(b));
}

// Calibre / Kindle / generic EPUB page-break hooks on id or class. Printed
// page-number markers (<span epub:type="pagebreak" title="12"/>, or the
// same as a class) are excluded: they mark where the paper edition turned
// a page, not a break the author wants.
bool nodeHasText(const pugi::xml_node& node);

bool looksLikePageBreakMarker(const pugi::xml_node& node) {
    const std::string etype = node.attribute("epub:type").as_string();
    if (etype.find("pagebreak") != std::string::npos) return false;
    if (node.attribute("title") && !nodeHasText(node)) return false;
    auto match = [](const char* raw) {
        if (!raw || !*raw) return false;
        std::string v;
        v.reserve(std::strlen(raw));
        for (const char* p = raw; *p; ++p)
            v.push_back((char)std::tolower((unsigned char)*p));
        return v.find("pagebreak") != std::string::npos
            || v.find("page-break") != std::string::npos
            || v.find("page_break") != std::string::npos
            || v.find("calibre_pb") != std::string::npos;
    };
    return match(node.attribute("id").as_string())
        || match(node.attribute("class").as_string());
}

// Anchor ids met while walking, waiting for the next emitted block (so a
// TOC entry "chapter.xhtml#s2" can land on the page where #s2 starts).
thread_local std::vector<std::string> g_pendingAnchors;

void collectAnchorIds(const pugi::xml_node& node, bool deep) {
    const char* id = node.attribute("id").as_string();
    if (id && *id) g_pendingAnchors.emplace_back(id);
    if (auto pos = node.attribute("data-filepos")) g_pendingAnchors.emplace_back(pos.value());
    const char* nm = node.attribute("name").as_string();
    if (nameEq(node, "a") && nm && *nm) g_pendingAnchors.emplace_back(nm);
    if (!deep) return;
    for (auto c : node.children()) {
        if (currentJobCancelled()) return;
        if (c.type() == pugi::node_element) collectAnchorIds(c, true);
    }
}

void attachPendingAnchors(Document* out, size_t from) {
    if (g_pendingAnchors.empty()) return;
    for (size_t i = from; i < out->blocks.size(); ++i) {
        Block& b = out->blocks[i];
        if (b.kind == BlockKind::PageBreak) continue;
        b.anchorIds.insert(b.anchorIds.end(), g_pendingAnchors.begin(),
                           g_pendingAnchors.end());
        g_pendingAnchors.clear();
        return;
    }
}

Block makeStyledBlock(BlockKind kind, int level, int listDepth, int quoteDepth,
                      const CssStyle& style) {
    Block b;
    b.kind = kind;
    b.level = level;
    b.listDepth = listDepth;
    b.quoteDepth = quoteDepth;
    b.cssLineHeightMul  = style.lineHeightMul;
    b.cssMarginTopEm    = style.marginTopEm;
    b.cssMarginBottomEm = style.marginBottomEm;
    b.cssTextIndentEm   = style.textIndentEm;
    b.cssTextAlign      = style.textAlign;
    b.cssFontRole       = (int8_t)style.fontRole;
    std::memcpy(b.cssFamilyKey, style.familyKey, sizeof(b.cssFamilyKey));
    b.cssFontSizeEm     = style.fontSizeEm;
    return b;
}

struct WalkEnv {
    Document* out;
    const HtmlToDocContext& ctx;
    const CssSheet* sheet;
};

// Emits the inline content `nodes` (text nodes and phrasing elements, in
// order) as blocks of `kind`. <img> inside the content becomes its own
// Image block between the text pieces (an in-flow figure, or an inline
// image when text surrounds it). `marker` (list bullet/number) prefixes the
// first text block. `splitOnBreak` makes each <br> end the block: a <div>
// whose paragraphs are separated only by <br> reads as paragraphs.
// Returns true when at least one block was emitted.
bool emitInlineGroup(const std::vector<pugi::xml_node>& nodes, BlockKind kind,
                     int level, int listDepth, int quoteDepth,
                     const CssStyle& style, const WalkEnv& env,
                     const std::string& marker = {}, bool splitOnBreak = false) {
    Document* out = env.out;
    const size_t blocksBefore = out->blocks.size();
    Block b = makeStyledBlock(kind, level, listDepth, quoteDepth, style);
    bool markerPending = !marker.empty();
    auto flushText = [&]() {
        collapseWhitespace(b.runs);
        while (!b.runs.empty() && b.runs.back().kind == InlineKind::LineBreak)
            b.runs.pop_back();
        if (!b.runs.empty() && !isEffectivelyEmpty(b.runs)) {
            if (markerPending) {
                b.runs.insert(b.runs.begin(), InlineRun{InlineKind::Text, marker, 0});
                markerPending = false;
            }
            out->blocks.push_back(std::move(b));
        }
        b = makeStyledBlock(kind, level, listDepth, quoteDepth, style);
    };
    ImageSink sink = [&](const pugi::xml_node& img) {
        if (!env.ctx.readImage) return;
        flushText();
        // A picture inside a text block is an in-flow figure, never a
        // full-page plate. With text around it (logo, icon) it flows inline.
        const bool isInline = imageIsInline(img, ownStyleOf(img, *env.sheet));
        emitImage(img, out, env.ctx, quoteDepth, false, isInline);
    };
    const InlineKind baseKind = styledKind(InlineKind::Text, style);
    for (const auto& n : nodes) {
        if (currentJobCancelled()) return false;
        if (n.type() == pugi::node_pcdata || n.type() == pugi::node_cdata) {
            InlineRun run{baseKind, n.value(), 0};
            applyRunStyle(&run, &style);
            const auto raw = trim(run.text);
            size_t delim = 0;
            if (!raw.empty() && mathEnd(raw, 0, &delim) == raw.size() && delim == 2 &&
                    (raw[0] == '$' || raw[1] == '[')) {
                flushText();
                Block equation;
                equation.kind = BlockKind::MathBlock;
                appendMath(trim(raw.substr(2, raw.size()-4)), equation.runs);
                if (!equation.runs.empty()) out->blocks.push_back(std::move(equation));
            } else appendFlowText(std::move(run), b.runs);
            continue;
        }
        if (n.type() != pugi::node_element) continue;
        if (isEquation(n) && displayMath(n)) {
            flushText();
            Block equation;
            equation.kind = BlockKind::MathBlock;
            appendMath(structuredMath(equationNode(n)), equation.runs);
            if (!equation.runs.empty()) out->blocks.push_back(std::move(equation));
            continue;
        }
        if (splitOnBreak && nameEq(n, "br")) {
            flushText();
            continue;
        }
        if (nameEq(n, "svg")) { svgImagesToSink(n, &sink); continue; }
        if (isNonContentTag(n)) continue;
        collectAnchorIds(n, true);
        collectInlines(n, b.runs, baseKind, env.sheet, &style, &sink);
    }
    flushText();
    attachPendingAnchors(out, blocksBefore);
    return out->blocks.size() > blocksBefore;
}

std::vector<pugi::xml_node> childNodes(const pugi::xml_node& node) {
    std::vector<pugi::xml_node> v;
    for (auto c : node.children()) {
        if (currentJobCancelled()) return {};
        v.push_back(c);
    }
    return v;
}

// A block element whose children are all inline content (<p>, <h2>, <dt>…).
void appendBlockKind(BlockKind kind, int level, int listDepth, int quoteDepth,
                     const pugi::xml_node& node, const CssStyle& style,
                     const WalkEnv& env) {
    Document* out = env.out;
    const size_t blocksBefore = out->blocks.size();
    collectAnchorIds(node, false);
    emitInlineGroup(childNodes(node), kind, level, listDepth, quoteDepth, style, env);

    // Preserve author blank lines: a paragraph element that yielded no content
    // block at all (empty <p>, <p><br/></p>, whitespace-only) becomes ONE empty
    // paragraph, which the layout renders as a blank-line gap. The dense "web"
    // preset strips these again in normalizeCompactText(), so only the faithful
    // presets (publish / fresh / note / vertical) keep them. Consecutive blanks
    // and leading/post-page-break blanks are collapsed so spacing can't run away.
    if (kind == BlockKind::Paragraph && out->blocks.size() == blocksBefore
            && !out->blocks.empty()) {
        const Block& prev = out->blocks.back();
        const bool prevBlank =
            prev.kind == BlockKind::Paragraph && isEffectivelyEmpty(prev.runs);
        const bool prevBreak = prev.kind == BlockKind::PageBreak;
        if (!prevBlank && !prevBreak) {
            Block blank = makeStyledBlock(kind, level, listDepth, quoteDepth, style);
            // A single line-break makes the layout emit one empty line (a real
            // blank line) instead of skipping the empty block. normalizeCompactText
            // (web preset) still treats a break-only paragraph as empty and drops it.
            blank.runs.push_back(InlineRun{InlineKind::LineBreak, "", 0});
            out->blocks.push_back(std::move(blank));
        }
    }
}

bool nodeHasText(const pugi::xml_node& node) {
    for (auto child : node.children()) {
        if (currentJobCancelled()) return false;
        if (child.type() == pugi::node_pcdata
                || child.type() == pugi::node_cdata) {
            const char* text = child.value();
            while (*text && std::isspace((unsigned char)*text)) ++text;
            if (*text) return true;
        } else if (child.type() == pugi::node_element && nodeHasText(child)) {
            return true;
        }
    }
    return false;
}

bool imageIsInline(const pugi::xml_node& node, const CssStyle& style) {
    if (style.cssFloat > 0) return true;
    for (auto sibling : node.parent().children()) {
        if (sibling == node) continue;
        if (sibling.type() == pugi::node_pcdata
                || sibling.type() == pugi::node_cdata) {
            const char* text = sibling.value();
            while (*text && std::isspace((unsigned char)*text)) ++text;
            if (*text) return true;
        } else if (sibling.type() == pugi::node_element
                && !isBlockTag(sibling) && nodeHasText(sibling)) {
            return true;
        }
    }
    return false;
}

// Load the bitmap referenced by an <img>/<image> node and append an Image
// block. When the bitmap cannot be loaded, the alt text stands in as a paragraph.
void emitImage(const pugi::xml_node& node, Document* out, const HtmlToDocContext& ctx,
               int quoteDepth, bool fullPage, bool inlineImage) {
    if (!ctx.readImage) return;
    // <img src> for HTML, <image xlink:href> inside SVG wrappers (common for
    // EPUB cover pages).
    const char* src = node.attribute("src").as_string();
    if (!src || !*src) src = node.attribute("xlink:href").as_string();
    if (!src || !*src) src = node.attribute("href").as_string();
    if (node.attribute("recindex")) src = node.attribute("recindex").as_string();
    if (!src || !*src) return;
    std::vector<uint8_t> imgData;
    if (!ctx.readImage(src, &imgData) || (!ctx.deferImages && imgData.empty())) {
        if (ctx.log) {
            ctx.log->log(LogLevel::Warn, "html",
                         ("cannot load image src=" + std::string(src)).c_str());
        }
        const std::string alt = trim(node.attribute("alt").as_string());
        if (!alt.empty() && !fullPage) {
            Block b;
            b.kind = BlockKind::Paragraph;
            b.quoteDepth = quoteDepth;
            b.runs.push_back(InlineRun{InlineKind::Emphasis, alt, 0});
            out->blocks.push_back(std::move(b));
        }
        return;
    }

    ImageData img;
    img.rawBytes = std::move(imgData);
    img.altText = node.attribute("alt").as_string();
    // An ordinary illustration's alt label is not evidence of mathematics.
    std::string source = node.attribute("data-tex").value();
    if (source.empty()) source = node.attribute("data-latex").value();
    const bool mathRole = std::string_view(node.attribute("role").value()) == "math" ||
                          hasClass(node, "math") || hasClass(node, "equation") ||
                          hasClass(node, "formula") || hasClass(node, "latex");
    identifyMathImage(img, mathRole, std::move(source));
    if (img.formula) fullPage = false;
    int w = 0, h = 0;
    if (imageInfo(img.rawBytes.data(), img.rawBytes.size(), &w, &h)) {
        img.width = w;
        img.height = h;
    }
    int idx = (int)out->images.size();
    out->images.push_back(std::move(img));

    Block b;
    b.kind = BlockKind::Image;
    b.imageIndex = idx;
    b.quoteDepth = quoteDepth;
    b.imageFullPage = fullPage;
    b.imageInline = inlineImage && !fullPage;
    out->blocks.push_back(std::move(b));
}

void walkBlocks(const pugi::xml_node& node, Document* out, int listDepth, int quoteDepth,
                const HtmlToDocContext& ctx,
                const CssSheet& sheet, const CssStyle& inh);

// <pre>: whitespace and line breaks are kept; each source line becomes a
// Code run separated by LineBreak runs (the layout engines break there).
void emitPre(const pugi::xml_node& node, int quoteDepth, const CssStyle& style,
             const WalkEnv& env) {
    std::vector<InlineRun> runs;
    collectText(node, runs, InlineKind::Code);
    std::string flat;
    for (auto& r : runs) {
        if (r.kind == InlineKind::LineBreak) flat.push_back('\n');
        else flat += r.text;
    }
    // HTML drops one newline right after <pre>.
    if (!flat.empty() && flat[0] == '\r') flat.erase(0, 1);
    if (!flat.empty() && flat[0] == '\n') flat.erase(0, 1);
    while (!flat.empty() && (flat.back() == '\n' || flat.back() == '\r' || flat.back() == ' '))
        flat.pop_back();
    if (flat.empty()) return;
    Block b = makeStyledBlock(BlockKind::CodeBlock, 0, 0, quoteDepth, style);
    size_t start = 0;
    while (start <= flat.size()) {
        size_t end = flat.find('\n', start);
        std::string line = flat.substr(start, end == std::string::npos
                                                  ? std::string::npos : end - start);
        if (!line.empty() && line.back() == '\r') line.pop_back();
        // Tabs to spaces: most fonts have no glyph for U+0009.
        std::string expanded;
        int col = 0;
        for (char c : line) {
            if (c == '\t') {
                do { expanded.push_back(' '); ++col; } while (col % 4);
            } else {
                expanded.push_back(c);
                if (((unsigned char)c & 0xC0) != 0x80) ++col;
            }
        }
        if (expanded.empty()) expanded = " ";
        b.runs.push_back(InlineRun{InlineKind::Code, std::move(expanded), 0});
        if (end == std::string::npos) break;
        b.runs.push_back(InlineRun{InlineKind::LineBreak, {}, 0});
        start = end + 1;
    }
    env.out->blocks.push_back(std::move(b));
}

std::string listMarker(bool ordered, int number, int depth) {
    if (!ordered) {
        static const char* kBullets[] = {"\xE2\x80\xA2 ",   // •
                                         "\xE2\x97\xA6 ",   // ◦
                                         "\xE2\x96\xAA "};  // ▪
        return kBullets[std::min(depth, 2)];
    }
    return std::to_string(number) + ". ";
}

// <ul>/<ol>: one item block per <li> (with a bullet/number unless
// list-style:none), nested lists one level deeper.
void emitList(const pugi::xml_node& list, bool ordered, int listDepth,
              int quoteDepth, const CssStyle& listEff, const WalkEnv& env) {
    int number = 1;
    if (ordered) {
        const char* start = list.attribute("start").as_string();
        if (start && *start) number = std::atoi(start);
    }
    for (auto li : list.children()) {
        if (currentJobCancelled()) return;
        if (li.type() != pugi::node_element) continue;
        if (!nameEq(li, "li")) {
            // Stray content directly in a list: walk it as blocks.
            walkBlocks(li, env.out, listDepth, quoteDepth, env.ctx, *env.sheet, listEff);
            continue;
        }
        const CssStyle liOwn = ownStyleOf(li, *env.sheet);
        if (liOwn.displayNone == 1) continue;
        const CssStyle liEff = blockStyleFrom(liOwn, listEff);
        const char* value = li.attribute("value").as_string();
        if (ordered && value && *value) number = std::atoi(value);
        const std::string marker = liEff.listStyleNone == 1
            ? std::string() : listMarker(ordered, number, listDepth);
        const BlockKind kind = ordered ? BlockKind::OrderedItem : BlockKind::UnorderedItem;
        collectAnchorIds(li, false);

        bool itemEmitted = false;
        std::vector<pugi::xml_node> group;
        auto flushGroup = [&]() {
            if (group.empty()) return;
            if (emitInlineGroup(group, itemEmitted ? BlockKind::Paragraph : kind,
                                ordered ? number : 0, listDepth, quoteDepth, liEff,
                                env, itemEmitted ? std::string() : marker))
                itemEmitted = true;
            group.clear();
        };
        for (auto c : li.children()) {
            if (currentJobCancelled()) return;
            const bool inlineNode = c.type() != pugi::node_element
                || isInlineTag(c) || nameEq(c, "img") || nameEq(c, "image")
                || nameEq(c, "svg");
            if (inlineNode) { group.push_back(c); continue; }
            if (isNonContentTag(c)) continue;
            flushGroup();
            const CssStyle cOwn = ownStyleOf(c, *env.sheet);
            if (cOwn.displayNone == 1) continue;
            const CssStyle cEff = blockStyleFrom(cOwn, liEff);
            if (nameEq(c, "ul") || nameEq(c, "ol")) {
                emitList(c, nameEq(c, "ol"), listDepth + 1, quoteDepth, cEff, env);
            } else if (!itemEmitted && !hasBlockChild(c)) {
                // <li><p>text</p></li>: the first paragraph is the item text.
                collectAnchorIds(c, false);
                if (emitInlineGroup(childNodes(c), kind, ordered ? number : 0,
                                    listDepth, quoteDepth, cEff, env, marker))
                    itemEmitted = true;
            } else {
                walkBlocks(c, env.out, listDepth + 1, quoteDepth, env.ctx, *env.sheet, cEff);
            }
        }
        flushGroup();
        ++number;
    }
}

// <table>: a real grid (two or more columns somewhere) becomes a Table
// block; a one-column table is a layout box, so its cells are walked as
// ordinary blocks.
void emitTable(const pugi::xml_node& table, int listDepth, int quoteDepth,
               const CssStyle& eff, const WalkEnv& env) {
    std::vector<pugi::xml_node> rows;
    for (auto r : table.select_nodes(".//*[local-name()='tr']")) {
        if (currentJobCancelled()) return;
        // Skip rows of nested tables.
        pugi::xml_node p = r.node().parent();
        while (p && !nameEq(p, "table")) p = p.parent();
        if (p == table) rows.push_back(r.node());
    }
    // Columns that hold text. Empty cells (decorative bars, spacer columns
    // in InDesign callout boxes) do not make a layout table a data table.
    size_t maxCols = 0;
    for (const auto& r : rows) {
        if (currentJobCancelled()) return;
        size_t cols = 0;
        for (auto c : r.children()) {
            if (currentJobCancelled()) return;
            if (c.type() != pugi::node_element) continue;
            if ((nameEq(c, "td") || nameEq(c, "th")) && nodeHasText(c))
                cols += (size_t)std::max(1, c.attribute("colspan").as_int(1));
        }
        maxCols = std::max(maxCols, cols);
    }
    if (rows.empty() || maxCols < 2) {
        for (const auto& r : rows) {
            if (currentJobCancelled()) return;
            for (auto c : r.children()) {
                if (currentJobCancelled()) return;
                if (c.type() != pugi::node_element) continue;
                if (!nameEq(c, "td") && !nameEq(c, "th")) continue;
                walkBlocks(c, env.out, listDepth, quoteDepth, env.ctx, *env.sheet,
                           blockStyleFrom(ownStyleOf(c, *env.sheet), eff));
            }
        }
        if (rows.empty())
            walkBlocks(table, env.out, listDepth, quoteDepth, env.ctx, *env.sheet, eff);
        return;
    }
    if (auto cap = table.select_node("./*[local-name()='caption']").node())
        appendBlockKind(BlockKind::Paragraph, 0, listDepth, quoteDepth, cap,
                        blockStyleFrom(ownStyleOf(cap, *env.sheet), eff), env);
    Block b = makeStyledBlock(BlockKind::Table, 0, listDepth, quoteDepth, eff);
    for (const auto& r : rows) {
        if (currentJobCancelled()) return;
        TableRow row;
        for (auto c : r.children()) {
            if (currentJobCancelled()) return;
            if (c.type() != pugi::node_element) continue;
            const bool th = nameEq(c, "th");
            if (!th && !nameEq(c, "td")) continue;
            TableCell cell;
            cell.isHeader = th;
            cell.colspan = std::max(1, c.attribute("colspan").as_int(1));
            cell.rowspan = std::max(1, c.attribute("rowspan").as_int(1));
            const CssStyle cEff = blockStyleFrom(ownStyleOf(c, *env.sheet), eff);
            // Block content inside a cell (<p>, <div>) reads as one text
            // flow; paragraph boundaries become line breaks.
            std::function<void(const pugi::xml_node&)> gather = [&](const pugi::xml_node& n) {
                for (auto k : n.children()) {
                    if (currentJobCancelled()) return;
                    if (k.type() == pugi::node_element && !isInlineTag(k)
                        && !isNonContentTag(k) && !nameEq(k, "img")) {
                        if (!cell.runs.empty()
                            && cell.runs.back().kind != InlineKind::LineBreak)
                            cell.runs.push_back(InlineRun{InlineKind::LineBreak, {}, 0});
                        gather(k);
                        continue;
                    }
                    if (k.type() == pugi::node_pcdata || k.type() == pugi::node_cdata) {
                        cell.runs.push_back(InlineRun{th ? InlineKind::Strong
                                                         : styledKind(InlineKind::Text, cEff),
                                                      k.value(), 0});
                    } else if (k.type() == pugi::node_element && !isNonContentTag(k)) {
                        collectInlines(k, cell.runs, th ? InlineKind::Strong
                                                        : styledKind(InlineKind::Text, cEff),
                                       env.sheet, &cEff, nullptr);
                    }
                }
            };
            gather(c);
            collapseWhitespace(cell.runs);
            while (!cell.runs.empty() && cell.runs.back().kind == InlineKind::LineBreak)
                cell.runs.pop_back();
            row.cells.push_back(std::move(cell));
        }
        if (!row.cells.empty()) b.rows.push_back(std::move(row));
    }
    if (!b.rows.empty()) env.out->blocks.push_back(std::move(b));
}

// Group inline content found directly in a container (text,
// <span>, <a>…) is grouped into anonymous paragraphs styled by it.
void walkBlocks(const pugi::xml_node& node, Document* out, int listDepth, int quoteDepth,
                const HtmlToDocContext& ctx,
                const CssSheet& sheet, const CssStyle& inh) {
    const WalkEnv env{out, ctx, &sheet};
    std::vector<pugi::xml_node> group;
    auto flushGroup = [&]() {
        if (group.empty()) return;
        emitInlineGroup(group, BlockKind::Paragraph, 0, 0, quoteDepth, inh, env,
                        {}, /*splitOnBreak=*/true);
        group.clear();
    };
    for (auto child : node.children()) {
        if (currentJobCancelled()) return;
        if (child.type() == pugi::node_pcdata || child.type() == pugi::node_cdata) {
            group.push_back(child);
            continue;
        }
        if (child.type() != pugi::node_element) continue;
        // Local name: prefixed markup ("<html:p>") must dispatch the same as
        // unprefixed.
        const char* n = localName(child);
        if (!n || !*n) continue;
        if (isNonContentTag(child) && std::strcmp(n, "svg") != 0) continue;

        const CssStyle own = ownStyleOf(child, sheet);
        if (own.displayNone == 1) continue;
        const bool pageBreakMarker = looksLikePageBreakMarker(child);

        // Phrasing content (and inline pictures) joins the running group.
        const bool isImg = std::strcmp(n, "img") == 0 || std::strcmp(n, "image") == 0;
        if (!pageBreakMarker && own.pageBreakBefore != 1 && own.pageBreakAfter != 1
            && (isInlineTag(child) || (isImg && imageIsInline(child, own)))) {
            group.push_back(child);
            continue;
        }
        flushGroup();

        const CssStyle eff = blockStyleFrom(own, inh);
        if (own.pageBreakBefore == 1 || pageBreakMarker)
            emitPageBreak(out);

        // <svg> is not prose, but EPUB cover pages wrap the cover bitmap in
        // one. Pull out any <image> descendants and drop everything else.
        // An <svg> wrapper around a single <image> is the standard cover-page
        // idiom: the SVG asks for width/height 100%, so treat it as full-page.
        if (std::strcmp(n, "svg") == 0) {
            auto imgs = child.select_nodes(".//*[local-name()='image']");
            const bool loneImage = (imgs.size() == 1);
            for (auto im : imgs) {
                if (currentJobCancelled()) return;
                emitImage(im.node(), out, ctx, quoteDepth,
                          loneImage, false);
            }
            if (own.pageBreakAfter == 1) emitPageBreak(out);
            continue;
        }

        const size_t blocksBefore = out->blocks.size();
        collectAnchorIds(child, false);

        if (isImg) {
            // A block-level picture is a figure that fits the content box
            // like every reading system does (Readium CSS: max-width/height
            // 100%; crengine: fit page). Only a document that is nothing but
            // one image becomes a full-page plate (see appendHtmlToDocument).
            emitImage(child, out, ctx, quoteDepth,
                      false, imageIsInline(child, own));
        } else if (n[0] == 'h' && n[1] >= '1' && n[1] <= '6' && n[2] == 0) {
            appendBlockKind(BlockKind::Heading, n[1] - '0', 0, quoteDepth, child, eff, env);
        } else if (std::strcmp(n, "hr") == 0) {
            // A rule between scenes. Real chapter breaks come from the spine
            // (every XHTML starts a page) or from page-break CSS/classes,
            // handled above; a leading/trailing rule is dropped afterwards.
            Block b;
            b.kind = BlockKind::ThematicBreak;
            b.quoteDepth = quoteDepth;
            out->blocks.push_back(std::move(b));
        } else if (std::strcmp(n, "pre") == 0) {
            emitPre(child, quoteDepth, eff, env);
        } else if (std::strcmp(n, "ul") == 0 || std::strcmp(n, "ol") == 0) {
            emitList(child, std::strcmp(n, "ol") == 0, listDepth, quoteDepth, eff, env);
        } else if (std::strcmp(n, "li") == 0) {
            appendBlockKind(BlockKind::UnorderedItem, 0, listDepth, quoteDepth, child, eff, env);
        } else if (std::strcmp(n, "table") == 0) {
            emitTable(child, listDepth, quoteDepth, eff, env);
        } else if (std::strcmp(n, "blockquote") == 0) {
            walkBlocks(child, out, listDepth, quoteDepth + 1, ctx, sheet, eff);
        } else if (hasBlockChild(child)) {
            // Container (div/section/figure/main/…, or any unknown element
            // holding block content): walk its children.
            walkBlocks(child, out, listDepth, quoteDepth, ctx, sheet, eff);
        } else if (std::strcmp(n, "p") == 0 || std::strcmp(n, "dt") == 0
                   || std::strcmp(n, "dd") == 0 || std::strcmp(n, "figcaption") == 0
                   || std::strcmp(n, "caption") == 0 || std::strcmp(n, "summary") == 0) {
            appendBlockKind(BlockKind::Paragraph, 0, 0, quoteDepth, child, eff, env);
        } else {
            // A div (or other element) with only inline content acts as a
            // paragraph; <br> inside separates paragraphs.
            emitInlineGroup(childNodes(child), BlockKind::Paragraph, 0, 0, quoteDepth,
                            eff, env, {}, /*splitOnBreak=*/true);
        }
        attachPendingAnchors(out, blocksBefore);
        // A shaded note box covers everything the element produced. An inner
        // box already claimed its blocks and keeps its own id.
        if (own.backgroundGray > 0) {
            static std::atomic<uint32_t> nextBoxId{0};
            uint32_t id = ++nextBoxId;
            if (id == 0) id = ++nextBoxId;
            for (size_t k = blocksBefore; k < out->blocks.size(); ++k) {
                Block& bk = out->blocks[k];
                if (bk.boxId != 0 || bk.kind == BlockKind::PageBreak) continue;
                bk.boxId = id;
                bk.boxGray = (uint8_t)own.backgroundGray;
            }
        }
        if (own.pageBreakAfter == 1)
            emitPageBreak(out);
    }
    flushGroup();
}

}  // namespace html

void appendHtmlToDocument(const std::string& rawXml, const HtmlToDocContext& ctx, Document* out) {
    using namespace html;
    if (!out || currentJobCancelled()) return;
    auto log = ctx.log;
    const auto& docPath = ctx.path;
    const std::string xml = expandHtmlEntities(rawXml);
    pugi::xml_document doc;
    // Keep whitespace-only text: the space in "<i>a</i> <b>b</b>" separates
    // words. collapseWhitespace() applies HTML white-space rules later.
    const unsigned flags = pugi::parse_default | pugi::parse_ws_pcdata | pugi::parse_fragment;
    auto res = doc.load_string(xml.c_str(), flags);
    if (!res) {
        // Sloppy HTML ("<br>", "<img …>") — retry after HTML normalization;
        // if that still fails, keep the partial tree pugixml built so the
        // chapter is not lost.
        pugi::xml_document retry;
        auto res2 = retry.load_string(normalizeHtmlToXhtml(xml).c_str(), flags);
        if (res2) {
            doc.reset(retry);
        } else {
            if (log) {
                log->log(LogLevel::Warn, "html",
                         ("xhtml parse failed (" + std::string(res.description())
                          + "); using the part parsed before the error: "
                          + docPath).c_str());
            }
            if (!doc.first_child()) doc.reset(retry);
        }
    }
    if (rawXml.find("noteref") != std::string::npos) moveEpubFootnotes(doc, ctx.footnotes);
    g_pendingAnchors.clear();

    // Per-file cascade: stylesheets this file actually links, then its own
    // <style> blocks on top (document order == cascade order).
    CssSheet sheet;
    if (ctx.styles) sheet = *ctx.styles;
    for (auto ln : doc.select_nodes("//*[local-name()='link']")) {
        if (currentJobCancelled()) return;
        auto node = ln.node();
        std::string rel = node.attribute("rel").as_string();
        std::string href = node.attribute("href").as_string();
        if (href.empty()) continue;
        if (rel.find("stylesheet") == std::string::npos) continue;
        std::string cssText;
        if (ctx.readCss && ctx.readCss(href, &cssText)) {
            if (ctx.registerFonts) ctx.registerFonts(cssText, href);
            sheet.addSheet(cssText);
        }
    }
    for (auto sn : doc.select_nodes("//*[local-name()='style']")) {
        if (currentJobCancelled()) return;
        std::string cssText;
        for (auto c : sn.node().children()) {
            if (c.type() == pugi::node_pcdata || c.type() == pugi::node_cdata)
                cssText += c.value();
        }
        if (!cssText.empty()) {
            if (ctx.registerFonts) ctx.registerFonts(cssText, {});
            sheet.addSheet(cssText);
        }
    }

    auto body = doc.select_node("//*[local-name()='body']").node();
    if (!body) body = doc;

    // body style: page margins (margin + padding) and inherited defaults.
    CssStyle bodyEff = ownStyleOf(body, sheet);
    if (ctx.useBodyPageMargins && !out->hasCssPageMargin) {
        auto side = [](float m, float p) {
            return (m >= 0 ? m : 0.0f) + (p >= 0 ? p : 0.0f);
        };
        float t = side(bodyEff.marginTopEm,    bodyEff.paddingTopEm);
        float r = side(bodyEff.marginRightEm,  bodyEff.paddingRightEm);
        float b = side(bodyEff.marginBottomEm, bodyEff.paddingBottomEm);
        float l = side(bodyEff.marginLeftEm,   bodyEff.paddingLeftEm);
        if (t > 0 || r > 0 || b > 0 || l > 0) {
            out->hasCssPageMargin = true;
            out->cssPageMarginEm[0] = t;
            out->cssPageMarginEm[1] = r;
            out->cssPageMarginEm[2] = b;
            out->cssPageMarginEm[3] = l;
        }
    }

    CssStyle inh;
    inh.lineHeightMul = bodyEff.lineHeightMul;
    inh.textIndentEm  = bodyEff.textIndentEm;
    inh.fontRole      = bodyEff.fontRole;
    std::memcpy(inh.familyKey, bodyEff.familyKey, sizeof(inh.familyKey));
    inh.fontSizeEm    = bodyEff.fontSizeEm;
    inh.textAlign     = bodyEff.textAlign;
    inh.fontBold      = bodyEff.fontBold;
    inh.fontItalic    = bodyEff.fontItalic;

    if (!out->blocks.empty()) emitPageBreak(out);
    const size_t blocksBefore = out->blocks.size();
    walkBlocks(body, out, 0, 0, ctx, sheet, inh);
    g_pendingAnchors.clear();

    // A rule at the very start or end of a chapter is a chapter ornament;
    // the spine already starts a new page there.
    while (out->blocks.size() > blocksBefore
           && out->blocks.back().kind == BlockKind::ThematicBreak)
        out->blocks.pop_back();
    while (out->blocks.size() > blocksBefore
           && out->blocks[blocksBefore].kind == BlockKind::ThematicBreak)
        out->blocks.erase(out->blocks.begin() + (long)blocksBefore);

    // A document whose entire body is one image and no text is a cover or a
    // full-page plate, regardless of whether it used an <svg> wrapper.
    if (out->blocks.size() == blocksBefore + 1) {
        Block& only = out->blocks.back();
        if (only.kind == BlockKind::Image && !out->images[only.imageIndex].formula) only.imageFullPage = true;
    }

    for (size_t bi = blocksBefore; bi < out->blocks.size(); ++bi) {
        if (currentJobCancelled()) return;
        auto& block = out->blocks[bi];
        block.sourceSpineIndex = ctx.spineIndex;
        block.sourcePath = ctx.path;
        for (auto& run : block.runs)
            if (!run.linkTarget.empty() && run.linkTarget.front() == '#')
                run.linkTarget.insert(0, ctx.path);
    }
}
}  // namespace docucraft
