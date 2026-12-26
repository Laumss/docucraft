#include "epub_footnotes.h"

#include <cctype>
#include <cstring>
#include <initializer_list>
#include <string_view>
#include <utility>
#include <vector>

#include <pugixml.hpp>

namespace docucraft {

namespace {

constexpr const char* kBoxClass = "hc-note";
// Inline on purpose: MuPDF ranks a style attribute above every user !important
// rule, and the legacy parser reads it too, so both engines set the same note.
constexpr const char* kBoxStyle = "margin:0.2em 0 0.5em 1.5em;padding:0;text-indent:0";
constexpr const char* kParaStyle = "font-size:0.85em;margin:0;text-indent:0";
constexpr std::string_view kSpace = " \t\r\n";

const char* localName(const pugi::xml_node& n) {
    const char* name = n.name();
    const char* colon = std::strrchr(name, ':');
    return colon ? colon + 1 : name;
}

bool nameIs(const pugi::xml_node& n, const char* name) {
    return std::strcmp(localName(n), name) == 0;
}

bool nameIn(const pugi::xml_node& n, std::initializer_list<const char*> names) {
    for (const char* name : names) {
        if (nameIs(n, name)) return true;
    }
    return false;
}

bool isElement(const pugi::xml_node& n) {
    return n.type() == pugi::node_element;
}

bool isText(const pugi::xml_node& n) {
    return n.type() == pugi::node_pcdata || n.type() == pugi::node_cdata;
}

bool hasEpubType(const pugi::xml_node& n, std::string_view token) {
    std::string_view rest = n.attribute("epub:type").as_string();
    while (true) {
        const size_t start = rest.find_first_not_of(kSpace);
        if (start == std::string_view::npos) return false;
        rest.remove_prefix(start);
        const size_t end = rest.find_first_of(kSpace);
        if (rest.substr(0, end) == token) return true;
        if (end == std::string_view::npos) return false;
        rest.remove_prefix(end);
    }
}

bool isNote(const pugi::xml_node& n) {
    return isElement(n) && hasEpubType(n, "footnote");
}

bool isBox(const pugi::xml_node& n) {
    return isElement(n) && std::strcmp(n.attribute("class").as_string(), kBoxClass) == 0;
}

bool isPicture(const pugi::xml_node& n) {
    return isElement(n) && nameIn(n, {"img", "image", "svg"});
}

bool isPhrasing(const pugi::xml_node& n) {
    return isElement(n)
        && nameIn(n, {"a", "span", "em", "i", "b", "strong", "code", "sup", "sub", "small",
                      "big", "u", "s", "strike", "del", "ins", "mark", "abbr", "cite", "q",
                      "dfn", "kbd", "samp", "var", "time", "font", "ruby", "rb", "rt", "rp",
                      "rtc", "label", "bdi", "bdo", "wbr", "br", "tt", "nobr", "acronym"});
}

// Whitespace text, comments: nothing a reader would see.
bool isBlank(const pugi::xml_node& n) {
    if (isElement(n)) return false;
    if (!isText(n)) return true;
    return std::string_view(n.value()).find_first_not_of(kSpace) == std::string_view::npos;
}

bool hasBlockChild(const pugi::xml_node& n) {
    for (auto c : n.children()) {
        if (isElement(c) && !isPhrasing(c) && !isPicture(c) && !isNote(c) && !isBox(c)) return true;
    }
    return false;
}

void appendText(const pugi::xml_node& n, std::string* out) {
    for (auto c : n.children()) {
        if (isText(c)) *out += c.value();
        else if (isElement(c)) appendText(c, out);
    }
}

std::string trimmedText(const pugi::xml_node& n) {
    std::string text;
    appendText(n, &text);
    const size_t start = text.find_first_not_of(kSpace);
    if (start == std::string::npos) return {};
    return text.substr(start, text.find_last_not_of(kSpace) - start + 1);
}

// Compares note text with an alt attribute: whitespace and XML escaping differ
// between the two, and the parser may or may not have decoded the entities.
std::string noteKey(std::string_view text) {
    static constexpr std::pair<std::string_view, char> kEntities[] = {
        {"&quot;", '"'}, {"&apos;", '\''}, {"&amp;", '&'}, {"&lt;", '<'}, {"&gt;", '>'},
    };
    std::string key;
    key.reserve(text.size());
    for (size_t i = 0; i < text.size(); ++i) {
        if (kSpace.find(text[i]) != std::string_view::npos) continue;
        char c = text[i];
        for (const auto& [entity, plain] : kEntities) {
            if (text.compare(i, entity.size(), entity) == 0) {
                c = plain;
                i += entity.size() - 1;
                break;
            }
        }
        key.push_back(c);
    }
    return key;
}

struct Note {
    pugi::xml_node node;
    std::string id;
    std::string key;
    std::string label;
    bool moved = false;
};

void collect(const pugi::xml_node& parent, std::vector<Note>* notes,
             std::vector<pugi::xml_node>* refs) {
    for (auto c : parent.children()) {
        if (!isElement(c)) continue;
        if (isNote(c)) {
            std::string text;
            appendText(c, &text);
            notes->push_back(Note{c, c.attribute("id").as_string(), noteKey(text), {}, false});
        } else if (nameIs(c, "a") && hasEpubType(c, "noteref")) {
            refs->push_back(c);
        }
        collect(c, notes, refs);
    }
}

pugi::xml_node firstPicture(const pugi::xml_node& parent) {
    for (auto c : parent.children()) {
        if (!isElement(c)) continue;
        if (isPicture(c)) return c;
        if (auto inner = firstPicture(c)) return inner;
    }
    return {};
}

// The picture of an icon reference may hold a copy of the note, which beats
// the link target: books do get the target wrong (two references to one id).
Note* findNote(const pugi::xml_node& ref, std::vector<Note>* notes) {
    const std::string_view href = ref.attribute("href").as_string();
    const size_t hash = href.find('#');
    Note* byId = nullptr;
    if (hash != std::string_view::npos && hash + 1 < href.size()) {
        const std::string_view id = href.substr(hash + 1);
        for (Note& n : *notes) {
            if (n.id == id) {
                byId = &n;
                break;
            }
        }
    }
    const pugi::xml_node picture = firstPicture(ref);
    const char* alt = picture.attribute("alt").as_string();
    if (!*alt) alt = picture.attribute("zy-footnote").as_string();
    const std::string key = noteKey(alt);
    if (key.empty() || (byId && byId->key == key)) return byId;
    Note* byText = nullptr;
    for (Note& n : *notes) {
        if (n.key == key && (!byText || byText->moved)) byText = &n;
    }
    return byText ? byText : byId;
}

bool isInside(pugi::xml_node n, const pugi::xml_node& ancestor) {
    for (; n; n = n.parent()) {
        if (n == ancestor) return true;
    }
    return false;
}

// A new element after `anchor`; later notes of a paragraph follow earlier ones.
pugi::xml_node boxAfter(pugi::xml_node anchor) {
    while (isBox(anchor.next_sibling())) anchor = anchor.next_sibling();
    return anchor.parent().insert_child_after(pugi::node_element, anchor);
}

// The empty element that will hold the note cited by `ref`.
pugi::xml_node placeBox(const pugi::xml_node& ref) {
    pugi::xml_node top = ref;
    while (isPhrasing(top.parent())) top = top.parent();
    pugi::xml_node block = top.parent();

    for (pugi::xml_node n = block; isElement(n); n = n.parent()) {
        if (nameIs(n, "table")) return boxAfter(n);
    }
    const bool hasBlocks = hasBlockChild(block);
    if (!hasBlocks && nameIn(block, {"li", "dd"})) {
        return block.append_child(pugi::node_element);
    }
    if (!hasBlocks && !nameIs(block, "body")) return boxAfter(block);

    // Set directly in a container, like a stray <sup> after the paragraph or
    // heading it annotates: it joins that paragraph.
    pugi::xml_node prev = top.previous_sibling();
    while (prev && (isBlank(prev) || isNote(prev) || isBox(prev))) prev = prev.previous_sibling();
    if (isElement(prev) && nameIn(prev, {"p", "h1", "h2", "h3", "h4", "h5", "h6"})) {
        prev.append_move(top);
        return boxAfter(prev);
    }
    pugi::xml_node last = top;
    for (auto n = top.next_sibling(); n; n = n.next_sibling()) {
        if (isElement(n) && !isPhrasing(n) && !isPicture(n)) break;
        last = n;
    }
    return boxAfter(last);
}

void styleParagraph(pugi::xml_node p) {
    p.remove_attribute("class");
    p.remove_attribute("style");
    p.append_attribute("style") = kParaStyle;
}

pugi::xml_node newParagraph(pugi::xml_node box) {
    pugi::xml_node p = box.append_child("p");
    styleParagraph(p);
    return p;
}

// Moves the note's content into `box` as paragraphs: list wrappers go away
// (the common shape is <aside><ol><li>text</li></ol></aside>), loose inline
// content gets a paragraph, tables and the like stay whole.
void flattenInto(const pugi::xml_node& source, pugi::xml_node box, pugi::xml_node* open) {
    pugi::xml_node next;
    for (pugi::xml_node c = source.first_child(); c; c = next) {
        next = c.next_sibling();
        if (isText(c) || isPhrasing(c) || isPicture(c)) {
            if (!*open && isBlank(c)) continue;
            if (!*open) *open = newParagraph(box);
            open->append_move(c);
        } else if (!isElement(c)) {
            continue;
        } else if (nameIs(c, "p")) {
            *open = {};
            styleParagraph(box.append_move(c));
        } else if (nameIn(c, {"ol", "ul", "li", "div", "section", "aside", "article"})) {
            *open = {};
            flattenInto(c, box, open);
            *open = {};
        } else {
            *open = {};
            box.append_move(c);
        }
    }
}

// True when the note opens with its own mark ("1. …", "[1] …", "* …").
bool opensWithLabel(std::string_view text, std::string_view label) {
    std::string core;
    for (char c : label) {
        if (std::isalnum((unsigned char)c)) core.push_back(c);
    }
    if (core.empty()) core = label;

    static constexpr std::string_view kOpeners[] = {"[", "(", "（", "〔", "【"};
    bool skipped = true;
    while (skipped) {
        skipped = false;
        for (std::string_view opener : kOpeners) {
            if (text.substr(0, opener.size()) == opener) {
                text.remove_prefix(opener.size());
                skipped = true;
            }
        }
    }
    if (text.substr(0, core.size()) != core) return false;
    return text.size() == core.size() || !std::isalnum((unsigned char)text[core.size()]);
}

void pruneEmpty(pugi::xml_node n) {
    while (isElement(n) && nameIn(n, {"ol", "ul", "section", "div", "aside"})) {
        for (auto c : n.children()) {
            if (!isBlank(c)) return;
        }
        pugi::xml_node parent = n.parent();
        parent.remove_child(n);
        n = parent;
    }
}

void fillBox(pugi::xml_node box, Note* note, const std::string& label) {
    box.set_name("blockquote");
    if (!note->id.empty()) box.append_attribute("id") = note->id.c_str();
    box.append_attribute("class") = kBoxClass;
    box.append_attribute("style") = kBoxStyle;

    pugi::xml_node open;
    flattenInto(note->node, box, &open);

    if (!opensWithLabel(trimmedText(box), label)) {
        pugi::xml_node first = box.first_child();
        if (!nameIs(first, "p")) {
            first = box.prepend_child("p");
            styleParagraph(first);
        }
        const std::string mark = label + " ";
        first.prepend_child(pugi::node_pcdata).set_value(mark.c_str());
    }

    pugi::xml_node parent = note->node.parent();
    parent.remove_child(note->node);
    note->node = {};
    note->label = label;
    note->moved = true;
    pruneEmpty(parent);
}

bool containsSup(const pugi::xml_node& parent) {
    for (auto c : parent.children()) {
        if (isElement(c) && (nameIs(c, "sup") || containsSup(c))) return true;
    }
    return false;
}

void removePictures(pugi::xml_node parent) {
    pugi::xml_node next;
    for (pugi::xml_node c = parent.first_child(); c; c = next) {
        next = c.next_sibling();
        if (isPicture(c)) parent.remove_child(c);
        else if (isElement(c)) removePictures(c);
    }
}

// The note sits right below, so the reference stops being a link: <a> becomes
// a plain superscript, keeping only an id something may point at.
void rewriteRef(pugi::xml_node ref, const std::string& number) {
    bool superscript = containsSup(ref);
    for (pugi::xml_node p = ref.parent(); isPhrasing(p); p = p.parent()) {
        if (nameIs(p, "sup")) superscript = true;
    }
    pugi::xml_attribute next;
    for (pugi::xml_attribute a = ref.first_attribute(); a; a = next) {
        next = a.next_attribute();
        if (std::strcmp(a.name(), "id") != 0) ref.remove_attribute(a);
    }
    if (number.empty()) {
        removePictures(ref);
    } else {
        ref.remove_children();
        ref.append_child(pugi::node_pcdata).set_value(number.c_str());
    }
    ref.set_name(superscript ? "span" : "sup");
}

// Raw attribute values may hold a double quote from a single-quoted source;
// the writer always uses double quotes.
void escapeAttributeQuotes(const pugi::xml_node& parent) {
    for (auto c : parent.children()) {
        if (!isElement(c)) continue;
        for (auto a : c.attributes()) {
            if (!std::strchr(a.value(), '"')) continue;
            std::string value;
            for (const char* v = a.value(); *v; ++v) {
                if (*v == '"') value += "&quot;";
                else value.push_back(*v);
            }
            a.set_value(value.c_str());
        }
        escapeAttributeQuotes(c);
    }
}

struct StringWriter : pugi::xml_writer {
    std::string* out;
    explicit StringWriter(std::string* target) : out(target) {}
    void write(const void* data, size_t size) override {
        out->append(static_cast<const char*>(data), size);
    }
};

}  // namespace

void moveEpubFootnotes(pugi::xml_document& doc, EpubFootnoteStats* stats) {
    std::vector<Note> notes;
    std::vector<pugi::xml_node> refs;
    collect(doc, &notes, &refs);

    int moved = 0;
    int unresolved = 0;
    int nextNumber = 1;
    for (const pugi::xml_node& ref : refs) {
        Note* note = findNote(ref, &notes);
        if (!note || (note->node && isInside(ref, note->node))) {
            ++unresolved;
            continue;
        }
        const std::string refText = trimmedText(ref);
        std::string number;
        if (refText.empty()) {
            number = note->moved ? note->label : "[" + std::to_string(nextNumber) + "]";
        }
        if (!note->moved) {
            const pugi::xml_node box = placeBox(ref);
            if (!box) {
                ++unresolved;
                continue;
            }
            fillBox(box, note, refText.empty() ? number : refText);
            ++moved;
            if (refText.empty()) ++nextNumber;
        }
        rewriteRef(ref, number);
    }
    if (stats) {
        stats->moved += moved;
        stats->unresolved += unresolved;
        for (const Note& n : notes) {
            if (!n.moved) ++stats->orphans;
        }
    }
}

bool rewriteEpubFootnotes(const char* xhtml, size_t len, std::string* out,
                          EpubFootnoteStats* stats) {
    pugi::xml_document doc;
    // Keep everything as written: no entity decoding (&nbsp; has no XML meaning
    // and would come back as &amp;nbsp;), whitespace between inline elements,
    // doctype, comments.
    const unsigned flags = (pugi::parse_default & ~pugi::parse_escapes & ~pugi::parse_wconv_attribute)
                         | pugi::parse_ws_pcdata | pugi::parse_declaration | pugi::parse_doctype
                         | pugi::parse_comments | pugi::parse_pi;
    if (!doc.load_buffer(xhtml, len, flags, pugi::encoding_utf8)) return false;

    EpubFootnoteStats local;
    moveEpubFootnotes(doc, &local);
    if (stats) {
        stats->moved += local.moved;
        stats->unresolved += local.unresolved;
        stats->orphans += local.orphans;
    }
    if (local.moved == 0) return false;

    escapeAttributeQuotes(doc);
    out->clear();
    StringWriter writer(out);
    doc.save(writer, "", pugi::format_raw | pugi::format_no_escapes | pugi::format_no_declaration,
             pugi::encoding_utf8);
    return true;
}

}  // namespace docucraft
