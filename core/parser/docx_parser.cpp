#include "docx_parser.h"
#include "flow_math.h"
#include "structured_math.h"

#include <pugixml.hpp>

#include <algorithm>
#include <cctype>
#include <cstring>
#include <map>
#include <set>
#include <string_view>

#include "image/image_decoder.h"
#include "util/cancel.h"
#include "util/zip_reader.h"

namespace docucraft {
namespace {
using Node = pugi::xml_node;
using Nodes = std::vector<Node>;
using std::string;

// Producers can freely rename the w:, a: and r: namespace prefixes.
std::string_view local(const char* full) {
    const auto* p = std::strchr(full, ':');
    return p ? p + 1 : full;
}
Node child(Node node, std::string_view name) {
    for (auto n : node.children())
        if (local(n.name()) == name) return n;
    return {};
}
pugi::xml_attribute attr(Node node, std::string_view name) {
    for (auto a : node.attributes())
        if (local(a.name()) == name) return a;
    return {};
}
string val(Node n) { return attr(n, "val").value(); }
bool enabled(Node n) {
    if (!n) return false;
    auto v = val(n);
    return v != "0" && v != "false" && v != "off";
}
string key(string s) {
    s.erase(std::remove_if(s.begin(), s.end(), [](unsigned char c) {
        return std::isspace(c) || c == '-' || c == '_';
    }), s.end());
    for (auto& c : s) if (c >= 'A' && c <= 'Z') c += 'a' - 'A';
    return s;
}

int heading(const string& name) {
    if (name == "title" || name == "标题" || name == "標題" || name == "タイトル") return 1;
    if (name.size() < 2 || name.back() < '1' || name.back() > '6') return 0;
    const auto stem = name.substr(0, name.size() - 1);
    for (const auto* s : {"heading", "标题", "標題", "見出し", "titre", "überschrift", "título"})
        if (s == stem) return name.back() - '0';
    return 0;
}

// Relationship targets are package URIs. Only the ZIP is consulted.
string mediaName(const string& uri) {
    string name;
    for (size_t i = 0; i < uri.size(); ++i) {
        if (uri[i] == '%' && i + 2 < uri.size() && std::isxdigit((unsigned char)uri[i + 1])
                && std::isxdigit((unsigned char)uri[i + 2])) {
            auto hex = [](int c) { return c <= '9' ? c - '0' : std::tolower(c) - 'a' + 10; };
            name += char(hex(uri[i + 1]) * 16 + hex(uri[i + 2]));
            i += 2;
        } else name += uri[i];
    }
    if (name.empty() || name.find('\0') != string::npos || name.find(':') != string::npos) return {};
    if (name.front() == '/') name.erase(0, 1);
    else name = "word/" + name;
    name = std::filesystem::u8path(name).lexically_normal().generic_u8string();
    return name.compare(0, 11, "word/media/") == 0 ? name : string{};
}

// Properties are searched in direct, style, base-style order.
Node property(const Nodes& sources, const char* name) {
    for (auto n : sources)
        if (auto found = child(n, name)) return found;
    return {};
}
struct ListLevel {
    bool ordered = false;
    int start = 1;
};
struct Style {
    Nodes props;
    Nodes runProps;
    std::vector<string> names;
};

class WordReader {
    ZipReader& zip;
    Document& doc;
    pugi::xml_document styles, numbering, notes, body;
    std::map<string, Node> styleById, abstractById, listById, noteById;
    struct Relationship {
        string target;
        bool external;
    };
    using Relationships = std::map<string, Relationship>;
    Relationships mainRels, noteRels;
    std::set<string> shownNotes;
    std::map<string, int> imageByPath;
    std::map<string, std::map<int, int>> counters;
    float twipsPerEm = 240;

    bool load(const char* entry, pugi::xml_document& xml) {
        std::vector<uint8_t> bytes;
        return !currentJobCancelled() && zip.read(entry, &bytes) &&
               xml.load_buffer(bytes.data(), bytes.size(), pugi::parse_default | pugi::parse_ws_pcdata_single);
    }

    void loadRelationships(const char* path, Relationships& out) {
        pugi::xml_document rels;
        if (!load(path, rels)) return;
        for (Node rel : rels.document_element().children()) {
            if (currentJobCancelled()) return;
            const string id = attr(rel, "Id").value();
            if (id.empty()) continue;
            out[id] = {attr(rel, "Target").value(),
                       key(attr(rel, "TargetMode").value()) == "external"};
        }
    }

    // Relationship IDs are local to the XML part containing the reference.
    const Relationship* relationship(Node node, const string& id) const {
        const auto& rels = node.root() == notes ? noteRels : mainRels;
        const auto it = rels.find(id);
        return it == rels.end() ? nullptr : &it->second;
    }

    void readProperties() {
        pugi::xml_document core;
        if (load("docProps/core.xml", core)) {
            Node root = core.document_element();
            doc.title = child(root, "title").text().get();
            doc.author = child(root, "creator").text().get();
            if (doc.author.empty()) doc.author = child(root, "lastModifiedBy").text().get();
        }
        loadRelationships("word/_rels/document.xml.rels", mainRels);
        if (load("word/styles.xml", styles)) {
            for (Node n : styles.document_element().children()) {
                if (currentJobCancelled()) return;
                if (local(n.name()) == "style") styleById[attr(n, "styleId").value()] = n;
            }
            Node defaults = child(styles.document_element(), "docDefaults");
            Node props = child(child(defaults, "rPrDefault"), "rPr");
            int size = attr(child(props, "sz"), "val").as_int(24);
            if (size > 0 && size <= 3276) twipsPerEm = 10.f * size;
        }
        if (load("word/numbering.xml", numbering)) {
            for (Node n : numbering.document_element().children()) {
                if (currentJobCancelled()) return;
                if (local(n.name()) == "abstractNum") abstractById[attr(n, "abstractNumId").value()] = n;
                if (local(n.name()) == "num") listById[attr(n, "numId").value()] = n;
            }
        }
        if (load("word/footnotes.xml", notes)) {
            loadRelationships("word/_rels/footnotes.xml.rels", noteRels);
            for (Node n : notes.document_element().children()) {
                if (currentJobCancelled()) return;
                if (local(n.name()) == "footnote") noteById[attr(n, "id").value()] = n;
            }
        }
    }

    Style style(Node props, bool paragraph) const {
        Style out;
        if (paragraph) out.props.push_back(props);
        else out.runProps.push_back(props);
        string id = val(child(props, paragraph ? "pStyle" : "rStyle"));
        std::set<string> seen;
        while (!id.empty() && seen.insert(id).second && !currentJobCancelled()) {
            out.names.push_back(key(id));
            auto found = styleById.find(id);
            if (found == styleById.end()) break;
            Node def = found->second;
            out.names.push_back(key(val(child(def, "name"))));
            if (paragraph) out.props.push_back(child(def, "pPr"));
            out.runProps.push_back(child(def, "rPr"));
            id = val(child(def, "basedOn"));
        }
        return out;
    }

    ListLevel listLevel(const string& id, int depth) const {
        ListLevel format;
        auto it = listById.find(id);
        if (it == listById.end()) return format;
        auto base = abstractById.find(val(child(it->second, "abstractNumId")));
        auto apply = [&](Node level) {
            if (Node fmt = child(level, "numFmt")) format.ordered = val(fmt) != "bullet" && val(fmt) != "none";
            format.start = attr(child(level, "start"), "val").as_int(format.start);
        };
        if (base != abstractById.end())
            for (Node level : base->second.children())
                if (local(level.name()) == "lvl" && attr(level, "ilvl").as_int() == depth) apply(level);
        for (Node over : it->second.children()) {
            if (local(over.name()) != "lvlOverride" || attr(over, "ilvl").as_int() != depth) continue;
            apply(child(over, "lvl"));
            format.start = attr(child(over, "startOverride"), "val").as_int(format.start);
        }
        format.start = std::clamp(format.start, 0, 1000000000);
        return format;
    }

    Block paragraphStyle(const Style& s) {
        Block b;
        string align = val(property(s.props, "jc"));
        if (!align.empty()) b.cssTextAlign = align == "center" ? 1 : align == "right" || align == "end" ? 2 : 0;
        auto length = [&](Node n, const char* name) {
            return attr(n, name) ? std::max(0, attr(n, name).as_int()) / twipsPerEm : -1.f;
        };
        b.cssTextIndentEm = length(property(s.props, "ind"), "firstLine");
        Node spacing = property(s.props, "spacing");
        b.cssMarginTopEm = length(spacing, "before");
        b.cssMarginBottomEm = length(spacing, "after");
        const int outline = attr(property(s.props, "outlineLvl"), "val").as_int(-1);
        int level = outline >= 0 && outline < 9 ? std::min(6, outline + 1) : 0;
        bool listStyle = false;
        for (const auto& name : s.names) {
            if (outline < 0 && !level) level = heading(name);
            if (name == "quote" || name == "intensequote" || name == "引用") {
                b.kind = BlockKind::Blockquote;
                b.quoteDepth = 1;
            }
            if (name == "code" || name == "preformatted" || name == "代码") b.kind = BlockKind::CodeBlock;
            if (name == "listparagraph") listStyle = true;
        }
        Node num = property(s.props, "numPr");
        string id = val(child(num, "numId"));
        if (level) {
            b.kind = BlockKind::Heading;
            b.level = level;
        } else if (id != "0" && (!id.empty() || listStyle)) {
            b.listDepth = std::clamp(attr(child(num, "ilvl"), "val").as_int(), 0, 8);
            auto format = listLevel(id, b.listDepth);
            auto& state = counters[id];
            state.erase(state.upper_bound(b.listDepth), state.end());
            if (format.ordered) {
                b.kind = BlockKind::OrderedItem;
                auto& next = state.emplace(b.listDepth, format.start).first->second;
                b.level = next++;
                b.runs.push_back({InlineKind::Text, std::to_string(b.level) + ". "});
            } else {
                b.kind = BlockKind::UnorderedItem;
                b.runs.push_back({InlineKind::Text, "• "});
            }
        }
        return b;
    }

    InlineKind runKind(Node r, const Style& styleOfParagraph) const {
        auto rs = style(child(r, "rPr"), false);
        auto& props = rs.runProps;
        props.insert(props.end(), styleOfParagraph.runProps.begin(), styleOfParagraph.runProps.end());
        const auto pos = val(property(props, "vertAlign"));
        if (pos == "superscript") return InlineKind::Superscript;
        if (pos == "subscript") return InlineKind::Subscript;
        for (const auto& name : rs.names)
            if (name == "code" || name == "codechar" || name == "sourcecode") return InlineKind::Code;
        Node fonts = property(props, "rFonts");
        for (auto name : {"ascii", "hAnsi", "eastAsia"}) {
            auto family = key(attr(fonts, name).value());
            if (family.find("mono") != string::npos || family.find("courier") != string::npos ||
                family == "consolas" || family == "menlo") return InlineKind::Code;
        }
        if (enabled(property(props, "b"))) return InlineKind::Strong;
        if (enabled(property(props, "i"))) return InlineKind::Emphasis;
        return InlineKind::Text;
    }

    // Traverse wrapper elements (content controls, field results, tracked
    // insertions) iteratively. The visitor owns any subtree it consumes.
    template<class Visit>
    static void walk(Node root, Visit visit) {
        for (Node n = root.first_child(); n && n != root && !currentJobCancelled();) {
            const auto name = local(n.name());
            const bool skip = name == "del" || name == "moveFrom" ||
                (name == "Fallback" && child(n.parent(), "Choice"));
            if (!skip && !visit(n, name) && n.first_child()) {
                n = n.first_child();
                continue;
            }
            while (n && n != root && !n.next_sibling()) n = n.parent();
            if (n != root && n) n = n.next_sibling();
        }
    }

    int picture(Node drawing) {
        string id, alt;
        walk(drawing, [&](Node n, std::string_view name) {
            if (name == "blip") id = attr(n, "embed").value();
            if (name == "imagedata") id = attr(n, "id").value();
            if (name == "docPr") alt = attr(n, "descr").value();
            return false;
        });
        const auto* rel = relationship(drawing, id);
        if (!rel || rel->external) return -1;
        const auto path = mediaName(rel->target);
        if (path.empty()) return -1;
        auto existing = imageByPath.find(path);
        if (existing != imageByPath.end()) return existing->second;
        ImageData image;
        if (!zip.read(path, &image.rawBytes) || image.rawBytes.empty() ||
            !imageInfo(image.rawBytes.data(), image.rawBytes.size(), &image.width, &image.height)) return -1;
        image.altText = std::move(alt);
        const int index = static_cast<int>(doc.images.size());
        doc.images.push_back(std::move(image));
        imageByPath.emplace(path, index);
        return index;
    }

    string link(Node r, Node paragraph) const {
        for (Node n = r.parent(); n && n != paragraph; n = n.parent()) {
            if (local(n.name()) != "hyperlink") continue;
            const auto* rel = relationship(n, attr(n, "id").value());
            string url = rel ? rel->target : "";
            if (auto anchor = attr(n, "anchor")) url += "#" + string(anchor.value());
            return url;
        }
        return {};
    }

    // A paragraph can contain page breaks and drawings between two runs.
    // Keep the fragments in document order without duplicating list markers.
    std::vector<Block> paragraph(Node p, std::vector<string>* references) {
        const Style s = style(child(p, "pPr"), true);
        std::vector<Block> result;
        Block b = paragraphStyle(s);
        auto flush = [&] {
            if (b.runs.empty()) return;
            result.push_back(std::move(b));
            b = Block{};
            b.cssTextIndentEm = 0.f;
        };
        auto emitBlock = [&](BlockKind kind, int image = -1) {
            flush();
            Block item;
            item.kind = kind;
            item.imageIndex = image;
            result.push_back(std::move(item));
        };
        if (enabled(property(s.props, "pageBreakBefore"))) {
            Block br;
            br.kind = BlockKind::PageBreak;
            result.push_back(std::move(br));
        }
        walk(p, [&](Node n, std::string_view name) {
            if (name == "oMathPara") {
                flush();
                Block math;
                math.kind = BlockKind::MathBlock;
                appendMath(structuredMath(n), math.runs);
                if (!math.runs.empty()) result.push_back(std::move(math));
                return true;
            }
            if (name == "oMath") {
                auto tex = structuredMath(n);
                appendMath(tex, b.runs, "$" + tex + "$", link(n, p));
                return true;
            }
            if (name == "bookmarkStart") {
                b.anchorIds.emplace_back(attr(n, "name").value());
                return true;
            }
            if (name != "r") return name == "pPr";
            auto kind = runKind(n, s);
            const auto target = link(n, p);
            for (Node item : n.children()) {
                if (currentJobCancelled()) break;
                const auto what = local(item.name());
                InlineRun run;
                run.kind = kind;
                run.linkTarget = target;
                if (what == "t") run.text = item.text().get();
                else if (what == "tab") run.text = "\t";
                else if (what == "noBreakHyphen") run.text = "‑";
                else if (what == "br" && attr(item, "type").value() == std::string_view("page")) {
                    emitBlock(BlockKind::PageBreak);
                    continue;
                } else if (what == "br" || what == "cr") run.kind = InlineKind::LineBreak;
                else if (what == "drawing" || what == "pict" || what == "object" || what == "AlternateContent") {
                    int image = picture(item);
                    if (image >= 0) emitBlock(BlockKind::Image, image);
                    continue;
                } else if (what == "footnoteReference") {
                    string id = attr(item, "id").value();
                    if (id.empty()) continue;
                    run.kind = InlineKind::Superscript;
                    run.text = "[" + id + "]";
                    if (references && noteById.count(id) && shownNotes.insert(id).second)
                        references->push_back(id);
                } else continue;
                if (!run.text.empty() || run.kind == InlineKind::LineBreak)
                    b.runs.push_back(std::move(run));
            }
            return true;
        });
        flush();
        return result;
    }

    void footnotes(const std::vector<string>& ids) {
        for (const auto& id : ids) {
            if (currentJobCancelled()) return;
            bool first = true;
            walk(noteById.at(id), [&](Node n, std::string_view name) {
                if (name != "p") return false;
                for (auto& b : paragraph(n, nullptr)) {
                    if (!b.runs.empty()) {
                        b.kind = BlockKind::Paragraph;
                        b.cssFontSizeEm = .8f;
                        b.cssTextIndentEm = 1.f;
                        if (first) b.runs.insert(b.runs.begin(), InlineRun{InlineKind::Text, "[" + id + "] "});
                        first = false;
                    }
                    doc.blocks.push_back(std::move(b));
                }
                return true;
            });
        }
    }

    void table(Node tbl, std::vector<string>& refs) {
        Block grid;
        grid.kind = BlockKind::Table;
        // OOXML has a continuation cell on every row of a vertical span.
        // The layout engine expects only the origin cell, with a row count.
        using Origin = std::pair<size_t, size_t>;
        std::map<size_t, Origin> previous;
        std::vector<Block> pictures;
        for (Node tr : tbl.children()) {
            if (currentJobCancelled()) return;
            if (local(tr.name()) != "tr") continue;
            const auto trProps = child(tr, "trPr");
            const bool header = enabled(child(trProps, "tblHeader"));
            std::map<size_t, Origin> open;
            size_t column = 0;
            auto& row = grid.rows.emplace_back();
            for (Node tc : tr.children()) {
                if (currentJobCancelled()) return;
                if (local(tc.name()) != "tc") continue;
                const auto props = child(tc, "tcPr");
                const auto merge = child(props, "vMerge");
                auto span = attr(child(props, "gridSpan"), "val");
                auto prior = previous.find(column);
                if (merge && val(merge) != "restart" && prior != previous.end()) {
                    const auto [r, c] = prior->second;
                    auto& origin = grid.rows[r].cells[c];
                    if (!span || span.as_int() == origin.colspan) {
                        ++origin.rowspan;
                        open.insert(*prior);
                        column += origin.colspan;
                        continue;
                    }
                }
                if (merge && val(merge) == "restart")
                    open[column] = {grid.rows.size() - 1, row.cells.size()};
                auto& cell = row.cells.emplace_back();
                cell.colspan = std::clamp(span.as_int(1), 1, 64);
                cell.isHeader = header;
                column += cell.colspan;
                walk(tc, [&](Node n, std::string_view name) {
                    if (name != "p") return false;
                    for (auto& part : paragraph(n, &refs)) {
                        if (part.kind == BlockKind::Image) pictures.push_back(std::move(part));
                        if (part.runs.empty()) continue;
                        if (!cell.runs.empty()) cell.runs.push_back({InlineKind::LineBreak, ""});
                        for (auto& run : part.runs) cell.runs.push_back(std::move(run));
                    }
                    return true;
                });
            }
            previous = std::move(open);
        }
        if (!grid.rows.empty()) doc.blocks.push_back(std::move(grid));
        for (auto& b : pictures) doc.blocks.push_back(std::move(b));
    }

public:
    WordReader(ZipReader& file, Document& out) : zip(file), doc(out) {}
    bool read() {
        if (!load("word/document.xml", body)) return false;
        Node root = child(body.document_element(), "body");
        if (!root) return false;
        readProperties();
        walk(root, [&](Node n, std::string_view name) {
            std::vector<string> refs;
            if (name == "tbl") table(n, refs);
            else if (name == "p") {
                for (auto& b : paragraph(n, &refs)) {
                    if (doc.title.empty() && b.kind == BlockKind::Heading && b.level == 1)
                        for (const auto& run : b.runs) doc.title += run.text;
                    doc.blocks.push_back(std::move(b));
                }
            } else return false;
            footnotes(refs);
            return true;
        });
        return !doc.blocks.empty();
    }
};
}  // namespace

ink_status_t parseDocx(const std::filesystem::path& path, Document* out, Logger* log) {
    if (!out) return INK_ERR_INVALID_OPTIONS;
    if (currentJobCancelled()) return INK_ERR_CANCELLED;
    ZipReader zip;
    std::error_code ec;
    if (!std::filesystem::is_regular_file(path, ec)) return INK_ERR_OPEN_INPUT;
    Document parsed;
    const bool ok = zip.open(path, /*recover=*/false) && WordReader(zip, parsed).read();
    if (currentJobCancelled()) return INK_ERR_CANCELLED;
    if (!ok) {
        if (log) log->log(LogLevel::Error, "docx", "invalid DOCX package or document body");
        return INK_ERR_PARSE;
    }
    *out = std::move(parsed);
    return INK_OK;
}
}  // namespace docucraft
