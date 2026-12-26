#include "ebook_mobi_parser.h"

#include <algorithm>
#include <charconv>
#include <cctype>
#include <mupdf/fitz.h>
#include <pugixml.hpp>
#include <set>
#include <string_view>

#if DOCUCRAFT_HAS_LIBDEFLATE
#include <libdeflate.h>
#endif

#include "css_font_face.h"
#include "css_subset.h"
#include "html_normalizer.h"
#include "html_to_doc.h"
#include "palmdb.h"
#include "txt_parser.h"
#include "util/cancel.h"

namespace docucraft {
namespace {
using palm::be16;
using palm::be32;
using View = std::string_view;

uint32_t number(View value, int base = 10) {
    uint32_t n = 0;
    if (value.empty()) return UINT32_MAX;
    const auto end = value.data() + value.size();
    auto result = std::from_chars(value.data(), end, n, base);
    return result.ec == std::errc{} && result.ptr == end ? n : UINT32_MAX;
}

uint32_t kindleId(View value, View prefix) {
    if (value.substr(0, prefix.size()) != prefix) return UINT32_MAX;
    value.remove_prefix(prefix.size());
    return number(value.substr(0, value.find('?')), 32);
}

bool readInt(View& data, uint32_t& n) {
    n = 0;
    for (unsigned i = 0; i < 5 && !data.empty(); ++i) {
        uint8_t b = data.front();
        data.remove_prefix(1);
        if (n > UINT32_MAX >> 7) return false;
        n = (n << 7) | (b & 127);
        if (b & 128) return true;
    }
    return false;
}

// SKEL, FRAG and NCX use the same INDX container. TAGX specifies how the
// control bytes encode the number of values per tag in each row.
struct IndexRow {
    std::string key;
    uint32_t tag1 = UINT32_MAX, tag3 = UINT32_MAX, tag4 = 0;
    uint32_t start = UINT32_MAX, length = UINT32_MAX; // tag 6, a pair
};

bool readRow(View row, View tags, size_t controls, IndexRow& out) {
    if (row.empty()) return false;
    size_t keySize = uint8_t(row[0]);
    if (1 + keySize + controls > row.size()) return false;
    out.key = row.substr(1, keySize);
    auto flags = row.substr(1 + keySize, controls);
    row.remove_prefix(1 + keySize + controls);
    struct Group { uint8_t tag; uint32_t count; bool bytes; };
    std::vector<Group> groups;
    for (size_t i = 0; i < tags.size(); i += 4) {
        if (currentJobCancelled() || flags.empty()) return false;
        if (tags[i+3]) {
            flags.remove_prefix(1);
            continue;
        }
        const uint8_t mask = tags[i+2], value = mask & uint8_t(flags[0]);
        if (!value) continue;
        // A saturated multi-bit field uses a separate byte length. All
        // lengths precede the payload, in TAGX order.
        Group g{uint8_t(tags[i]), 0, value == mask && (mask & (mask - 1))};
        if (g.bytes) {
            if (!readInt(row, g.count)) return false;
        } else {
            g.count = (value / (mask & -mask)) * uint8_t(tags[i+1]);
        }
        groups.push_back(g);
    }
    for (const auto& g : groups) {
        if (g.count > row.size()) return false;
        View data = g.bytes ? row.substr(0,g.count) : row;
        uint32_t n = 0;
        while (g.bytes ? !data.empty() : n < g.count) {
            if (currentJobCancelled()) return false;
            uint32_t value;
            if (!readInt(data, value)) return false;
            if (g.tag == 1 && n == 0) out.tag1 = value;
            if (g.tag == 3 && n == 0) out.tag3 = value;
            if (g.tag == 4 && n == 0) out.tag4 = value;
            if (g.tag == 6 && n == 0) out.start = value;
            if (g.tag == 6 && n == 1) out.length = value;
            ++n;
        }
        if (g.bytes) row.remove_prefix(g.count);
        else row = data;
    }
    return true;
}

struct Index {
    std::vector<IndexRow> rows;
    std::vector<std::string> strings;

    bool load(PalmDb& db, size_t base, bool labels = false) {
        auto meta = db.read(base);
        if (meta.compare(0,4,"INDX")) return false;
        size_t pos = be32(meta,4), count = be32(meta,24), cncx = be32(meta,52);
        if (pos + 12 > meta.size() || meta.compare(pos,4,"TAGX") ||
            !count || base + count + cncx >= db.count()) return false;
        size_t size = be32(meta,pos+4), controls = be32(meta,pos+8);
        if (size < 12 || size % 4 || size > meta.size() - pos || !controls) return false;
        const View tags = View(meta).substr(pos + 12,size - 12);
        for (size_t i = 1; i <= count; ++i) {
            auto record = db.read(base + i);
            size_t idxt = be32(record,20), entries = be32(record,24);
            if (record.compare(0,4,"INDX") || idxt + 4 + entries*2 > record.size() ||
                record.compare(idxt,4,"IDXT") || entries + rows.size() > 500000) return false;
            for (size_t j = 0; j < entries; ++j) {
                if (currentJobCancelled()) return false;
                size_t offset = idxt + 4 + j*2;
                size_t first = be16(record,offset);
                size_t last = j+1 == entries ? idxt : be16(record,offset+2);
                if (first >= last || last > idxt) return false;
                auto row = View(record).substr(first,last-first);
                if (!readRow(row, tags, controls, rows.emplace_back())) return false;
            }
        }
        if (labels) {
            for (size_t i = 1; i <= cncx; ++i) {
                if (currentJobCancelled()) return false;
                strings.push_back(db.read(base + count + i));
            }
        }
        return true;
    }

    std::string label(uint32_t offset) const {
        const size_t block = offset >> 16, pos = offset & 65535;
        if (block >= strings.size() || pos >= strings[block].size()) return {};
        View data = View(strings[block]).substr(pos);
        uint32_t len;
        if (!readInt(data,len) || len > data.size()) return {};
        return std::string(data.substr(0,len));
    }
};

struct Chapter {
    size_t origin;
    std::string data;
    std::set<size_t> anchors;
};

ink_status_t readFlows(PalmDb& db, MobiHeader h, std::string& text, std::vector<View>& flows) {
    if (!h.fdst) {
        auto status = decompressMobiText(db,h,&text);
        if (status == INK_OK) flows.push_back(text);
        return status;
    }
    auto fdst = db.read(size_t(h.base) + h.fdst);
    size_t pos = be32(fdst,4), count = be32(fdst,8);
    if (fdst.compare(0,4,"FDST") || pos < 12 || pos > fdst.size() ||
        !count || count > (fdst.size() - pos) / 8) return INK_ERR_PARSE;
    // Some KF8 headers count just the HTML flow. Include the remaining
    // flows before decompression trims padding, subject to the same size cap.
    if (count > 1 && be32(fdst,pos) == 0 && be32(fdst,pos+4) == h.textLength)
        h.textLength = std::max(h.textLength, be32(fdst,pos + count*8 - 4));
    auto status = decompressMobiText(db,h,&text);
    if (status != INK_OK) return status;
    for (size_t i = 0; i < count; ++i, pos += 8) {
        if (currentJobCancelled()) return INK_ERR_CANCELLED;
        size_t begin = be32(fdst,pos), end = be32(fdst,pos+4);
        if (end < begin || end > text.size()) return INK_ERR_PARSE;
        flows.push_back(View(text).substr(begin,end-begin));
    }
    return INK_OK;
}

// A KF8 chapter stores its skeleton followed by a pool of fragments.
// SKEL and the decimal FRAG keys give absolute positions in the text
// flow. Tag 6 in FRAG addresses the corresponding fragment pool.
bool chaptersFor(PalmDb& db, const MobiHeader& h, View html,
                 std::vector<Chapter>& chapters, std::vector<size_t>& fragments) {
    if (!h.skel && !h.frag) {
        chapters.push_back({0,std::string(html),{}});
        return true;
    }
    Index skel, frag;
    if (!h.skel || !skel.load(db,size_t(h.base)+h.skel) ||
        (h.frag && !frag.load(db,size_t(h.base)+h.frag))) return false;
    size_t next = 0;
    for (size_t i = 0; i < skel.rows.size(); ++i) {
        if (currentJobCancelled()) return false;
        const auto& s = skel.rows[i];
        size_t start = s.start, length = s.length;
        size_t end = (i+1 == skel.rows.size()) ? html.size() : skel.rows[i+1].start;
        if (start > end || end > html.size() || length > end-start || s.tag1 > frag.rows.size()-next)
            return false;
        const auto skeleton = html.substr(start,length);
        const auto pool = html.substr(start+length,end-start-length);
        Chapter chapter{start,{},{}};
        size_t cursor = 0;
        for (uint32_t j = 0; j < s.tag1; ++j) {
            if (currentJobCancelled()) return false;
            const auto& f = frag.rows[next++];
            const size_t position = number(f.key);
            if (position < start + chapter.data.size() || position > end ||
                f.start > pool.size() || f.length > pool.size() - f.start) return false;
            size_t gap = position - start - chapter.data.size();
            if (gap > skeleton.size() - cursor || f.length > end - position) return false;
            chapter.data.append(skeleton.substr(cursor,gap));
            cursor += gap;
            chapter.data.append(pool.substr(f.start,f.length));
            fragments.push_back(position);
        }
        chapter.data.append(skeleton.substr(cursor));
        if (chapter.data.size() > end - start) return false;
        chapters.push_back(std::move(chapter));
    }
    return !chapters.empty() && next == frag.rows.size();
}

std::string chapterPath(size_t index) {
    return "mobi" + std::to_string(index) + ".xhtml";
}

void importToc(PalmDb& db, const MobiHeader& h, std::vector<Chapter>& chapters,
               const std::vector<size_t>& fragments, Document& doc) {
    Index ncx;
    if (!h.ncx || !ncx.load(db,size_t(h.base)+h.ncx,true)) return;
    for (const auto& row : ncx.rows) {
        if (currentJobCancelled()) return;
        auto title = ncx.label(row.tag3);
        if (title.empty()) continue;
        size_t target = row.tag1;
        if (target == UINT32_MAX && row.start < fragments.size())
            target = fragments[row.start] + row.length;
        auto after = std::upper_bound(chapters.begin(), chapters.end(), target,
            [](size_t pos, const Chapter& chapter) { return pos < chapter.origin; });
        if (after == chapters.begin()) continue;
        auto& chapter = *--after;
        if (target - chapter.origin >= chapter.data.size()) continue;
        const auto index = int(after - chapters.begin());
        chapter.anchors.insert(target - chapter.origin);
        doc.epubToc.push_back({palm::utf8(title,h.encoding), int(std::min(31u,row.tag4)) + 1,
            chapterPath(index), "filepos-" + std::to_string(target), index});
    }
}

// File positions count bytes before transcoding or HTML repair. Insert
// anchors in one pass, including NCX targets that share a chapter.
std::string addAnchors(Chapter& chapter) {
    View text(chapter.data);
    for (size_t i = 0; i + 7 <= text.size(); ++i) {
        if ((i & 4095) == 0 && currentJobCancelled()) return {};
        if (text[i] != 'f' && text[i] != 'F') continue;
        if (!std::equal(text.begin()+i,text.begin()+i+7,"filepos",
                [](unsigned char a, char b) { return std::tolower(a) == b; })) continue;
        size_t j = text.find_first_not_of(" \t\r\n",i+7);
        if (j == View::npos || text[j] != '=') continue;
        j = text.find_first_not_of(" \t\r\n\"'",j+1);
        if (j == View::npos) continue;
        size_t pos = number(text.substr(j,text.find_first_not_of("0123456789",j)-j));
        if (pos >= chapter.origin && pos - chapter.origin < text.size())
            chapter.anchors.insert(pos - chapter.origin);
    }
    if (chapter.anchors.empty()) return std::move(chapter.data);
    std::string result;
    size_t cursor = 0;
    for (size_t pos : chapter.anchors) {
        if (currentJobCancelled()) return {};
        if (pos < cursor) continue;
        auto id = "filepos-" + std::to_string(pos + chapter.origin);
        // An opening tag may implicitly end the previous paragraph. A
        // separate span before it would belong to that previous paragraph.
        if (text[pos] == '<' && pos + 1 < text.size() && std::isalpha(uint8_t(text[pos+1]))) {
            auto end = text.find_first_of(" \t\r\n/>",pos+1);
            if (end == View::npos) continue;
            result.append(text.substr(cursor,end-cursor));
            result += " data-filepos=\"" + id + "\"";
            cursor = end;
        } else {
            result.append(text.substr(cursor,pos-cursor));
            result += "<span id=\"" + id + "\"></span>";
            cursor = pos;
        }
    }
    result.append(text.substr(cursor));
    return result;
}

bool decodeFont(std::string data, std::vector<uint8_t>& font) {
    uint32_t length = be32(data,4), flags = be32(data,8);
    size_t offset = be32(data,12), keyLength = be32(data,16), key = be32(data,20);
    if (!length || length > 32u << 20 || offset < 24 || offset >= data.size()) return false;
    if (flags & 2) {
        if (!keyLength || key > offset || keyLength > offset - key) return false;
        size_t count = std::min<size_t>(keyLength == 16 ? 1024 : 1040, data.size() - offset);
        for (size_t i = 0; i < count; ++i) data[offset+i] ^= data[key+i%keyLength];
    }
    if (flags & 1) {
#if DOCUCRAFT_HAS_LIBDEFLATE
        font.resize(length);
        auto decoder = libdeflate_alloc_decompressor();
        if (!decoder) return false;
        auto result = libdeflate_zlib_decompress(decoder, data.data()+offset, data.size()-offset,
                                                font.data(), font.size(), nullptr);
        libdeflate_free_decompressor(decoder);
        return result == LIBDEFLATE_SUCCESS;
#else
        return false;
#endif
    }
    if (length > data.size() - offset) return false;
    font.assign(data.begin() + offset, data.begin() + offset + length);
    return true;
}

void loadFonts(PalmDb& db, const MobiHeader& h, const std::vector<FontFaceDecl>& declarations,
               Document& doc) {
    for (size_t i = h.firstImage; i < db.count() && doc.embeddedFonts.size() < kMaxEmbeddedFonts; ++i) {
        if (currentJobCancelled()) return;
        if (db.read(i,4) != "FONT") continue;
        EmbeddedFontData font;
        if (!decodeFont(db.read(i), font.bytes)) continue;
        font.sourcePath = "FONT-" + std::to_string(i);
        for (const auto& decl : declarations) {
            if (currentJobCancelled()) return;
            for (const auto& url : decl.urls) {
                if (kindleId(url,"kindle:embed:") != i - h.firstImage + 1) continue;
                font.familyKeys.push_back(normalizeFamilyKey(decl.family));
                font.bold |= decl.bold;
                font.italic = decl.italic && (font.familyKeys.size() == 1 || font.italic);
            }
        }
        doc.embeddedFonts.push_back(std::move(font));
    }
}

ink_status_t readBook(PalmDb& db, const MobiHeader& h, Document& doc, Logger* log) {
    std::string raw;
    std::vector<View> flows;
    auto status = readFlows(db,h,raw,flows);
    if (status != INK_OK) return status;
    if (h.version == 0) {
        // Classic PalmDOC may contain plain paragraphs instead of HTML.
        auto first = raw.find_first_not_of(" \t\r\n");
        if (first != std::string::npos && raw[first] != '<')
            return parseTxtFromString(palm::utf8(raw,h.encoding), &doc) ? INK_OK : INK_ERR_PARSE;
    }
    std::vector<Chapter> chapters;
    std::vector<size_t> fragments;
    if (!chaptersFor(db,h,flows[0],chapters,fragments))
        return INK_ERR_PARSE;
    importToc(db,h,chapters,fragments,doc);
    CssSheet global;
    std::vector<FontFaceDecl> declarations;
    bool linked = false;
    for (const auto& chapter : chapters) {
        if (currentJobCancelled()) return INK_ERR_CANCELLED;
        if (chapter.data.find("kindle:flow:") != std::string::npos) {
            linked = true;
            break;
        }
    }
    if (!linked) {
        for (size_t i = 1; i < flows.size(); ++i) {
            if (currentJobCancelled()) return INK_ERR_CANCELLED;
            if (flows[i].find('{') == View::npos) continue;
            auto css = palm::utf8(flows[i],h.encoding);
            global.addSheet(css);
            collectFontFaces(css,&declarations);
        }
    }
    HtmlToDocContext ctx;
    ctx.log = log;
    ctx.styles = &global;
    ctx.readImage = [&](View src, std::vector<uint8_t>* out) {
        uint32_t n = src.substr(0,7) == "kindle:" ? kindleId(src,"kindle:embed:") : number(src);
        if (!n || n > db.count()) return false;
        auto data = db.read(size_t(h.firstImage) + n - 1);
        if (!palm::imageExtension(data)) return false;
        out->assign(data.begin(),data.end());
        return true;
    };
    ctx.readCss = [&](View src, std::string* out) {
        auto n = kindleId(src,"kindle:flow:");
        if (!n || n >= flows.size()) return false;
        *out = palm::utf8(flows[n],h.encoding);
        return true;
    };
    std::set<std::string> seenStyles;
    ctx.registerFonts = [&](const auto& css, const auto& href) {
        if (href.empty() || seenStyles.insert(href).second) collectFontFaces(css, &declarations);
    };
    for (size_t i = 0; i < chapters.size(); ++i) {
        if (currentJobCancelled()) return INK_ERR_CANCELLED;
        ctx.path = chapterPath(i);
        ctx.spineIndex = int(i);
        auto text = palm::utf8(addAnchors(chapters[i]), h.encoding);
        appendHtmlToDocument(normalizeHtmlToXhtml(text),ctx,&doc);
    }
    if (h.version >= 8) loadFonts(db,h,declarations,doc);
    return doc.blocks.empty() ? INK_ERR_PARSE : INK_OK;
}

bool isUnicodeSpace(int cp) {
    return (cp >= 9 && cp <= 13) || cp == 32 || cp == 0x85 || cp == 0xa0 ||
           cp == 0x1680 || (cp >= 0x2000 && cp <= 0x200a) || cp == 0x2028 ||
           cp == 0x2029 || cp == 0x202f || cp == 0x205f || cp == 0x3000;
}

// Only count body text. In a KF8 book the generated navigation chapter
// can have many links even when every reading page is a single image.
bool hasProse(pugi::xml_node parent, size_t& digits) {
    for (auto node : parent.children()) {
        if (currentJobCancelled()) return true;
        if (node.type() == pugi::node_pcdata || node.type() == pugi::node_cdata) {
            for (const char* p = node.value(); *p;) {
                if (currentJobCancelled()) return true;
                int cp;
                p += fz_chartorune(&cp, p);
                if (cp >= '0' && cp <= '9') ++digits;
                else if (!isUnicodeSpace(cp)) return true;
            }
        } else if (node.type() == pugi::node_element) {
            const View tag = node.name();
            if (tag == "head" || tag == "title" || tag == "script" || tag == "style" ||
                tag == "nav" || View(node.attribute("epub:type").value()) == "toc" ||
                View(node.attribute("id").value()) == "calibre_generated_inline_toc") continue;
            if (hasProse(node, digits)) return true;
        }
    }
    return false;
}
}  // namespace

bool isMobiComicBook(const std::filesystem::path& path, ink_status_t* status) {
    auto finish = [status](bool comic, ink_status_t code = INK_OK) {
        if (currentJobCancelled()) code = INK_ERR_CANCELLED;
        if (status) *status = code;
        return code == INK_OK && comic;
    };
    PalmDb db;
    MobiHeader h;
    auto result = openPalmDb(path, &db);
    if (result == INK_OK) result = parseMobiHeader(db, &h);
    if (result != INK_OK) return finish(false, result);
    size_t images = 0;
    for (size_t i = h.firstImage; i < db.count(); ++i) {
        if (currentJobCancelled()) return finish(false, INK_ERR_CANCELLED);
        if (palm::imageExtension(db.read(i,12))) ++images;
    }
    if (!images) return finish(false);
    if (h.fixedLayout || !h.textLength) return finish(true);
    std::string text;
    std::vector<View> flows;
    result = readFlows(db,h,text,flows);
    if (result != INK_OK) return finish(false, result);
    std::vector<Chapter> chapters;
    std::vector<size_t> fragments;
    if (!chaptersFor(db,h,flows.front(),chapters,fragments))
        return finish(false, INK_ERR_PARSE);
    size_t digits = 0;
    for (const auto& chapter : chapters) {
        if (currentJobCancelled()) return finish(false, INK_ERR_CANCELLED);
        pugi::xml_document dom;
        auto parse = [&](const std::string& html) {
            const auto xml = normalizeHtmlToXhtml(palm::utf8(html, h.encoding));
            return dom.load_string(xml.c_str(), pugi::parse_default | pugi::parse_fragment);
        };
        if (!parse(chapter.data)) return finish(false, INK_ERR_PARSE);
        if (h.version < 8) {
            // MOBI6 places its generated TOC at a byte offset in the body.
            // Leave any reading pages after its page break in the probe.
            auto toc = dom.select_node("//guide/reference[@type='toc']").node();
            size_t pos = toc.attribute("filepos").as_uint(UINT32_MAX);
            if (pos < chapter.data.size() && chapter.data[pos] == '<') {
                auto end = chapter.data.find("<mbp:pagebreak",pos);
                if (end != View::npos && !parse(chapter.data.substr(0,pos) + chapter.data.substr(end)))
                    return finish(false, INK_ERR_PARSE);
            }
        }
        if (hasProse(dom,digits)) return finish(false);
    }
    return finish(digits == 0 || (images >= 3 && digits <= 4 * images));
}

ink_status_t parseEbookMobi(const std::filesystem::path& path, Document* out, Logger* log) {
    if (!out) return INK_ERR_INVALID_OPTIONS;
    PalmDb db;
    MobiHeader h;
    auto status = openPalmDb(path,&db);
    if (status != INK_OK) return status;
    status = parseMobiHeader(db,&h);
    if (status != INK_OK) return status;
    Document doc;
    doc.title = h.title.empty() ? path.stem().u8string() : h.title;
    doc.author = h.author;
    status = readBook(db,h,doc,log);
    if (currentJobCancelled()) return INK_ERR_CANCELLED;
    if (status == INK_OK) *out = std::move(doc);
    return status;
}
}  // namespace docucraft
