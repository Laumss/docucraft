#include "epub_parser.h"
#include "html_to_doc.h"
#include "flow_math.h"
#include "html_normalizer.h"

#include <pugixml.hpp>

#include <algorithm>
#include <cctype>
#include <cstdio>
#include <cstring>
#include <functional>
#include <map>
#include <memory>
#include <set>
#include <sstream>

#include "util/cancel.h"
#include "css_font_face.h"
#include "epub_footnotes.h"

#include "../util/natural_sort.h"
#include "../util/zip_reader.h"
#include "txt_parser.h"

namespace docucraft {

namespace {

using html::trim;
using html::nameEq;
using html::collapseWhitespaceText;

std::string parentPath(const std::string& s) {
    size_t p = s.find_last_of('/');
    if (p == std::string::npos) return "";
    return s.substr(0, p + 1);
}

int hexVal(char c) {
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'f') return c - 'a' + 10;
    if (c >= 'A' && c <= 'F') return c - 'A' + 10;
    return -1;
}

// EPUB hrefs are URLs: percent-escapes must be decoded before matching a zip
// entry name, and backslashes (seen in malformed books) normalised to '/'.
std::string urlDecode(const std::string& in) {
    std::string out;
    out.reserve(in.size());
    for (size_t i = 0; i < in.size(); ++i) {
        if (in[i] == '%' && i + 2 < in.size()) {
            int hi = hexVal(in[i + 1]), lo = hexVal(in[i + 2]);
            if (hi >= 0 && lo >= 0) {
                out.push_back((char)((hi << 4) | lo));
                i += 2;
                continue;
            }
        }
        out.push_back(in[i] == '\\' ? '/' : in[i]);
    }
    return out;
}

// Resolve `href` (relative or absolute-in-container) against `baseDir`,
// collapsing "." and ".." segments. `baseDir` must end in '/' or be empty.
//
// Without this, "../images/a.jpg" inside OEBPS/text/ch1.xhtml was pasted onto
// the OPF dir verbatim and never matched a zip entry — images silently
// vanished from the output.
std::string resolvePath(const std::string& baseDir, const std::string& hrefIn) {
    std::string href = urlDecode(hrefIn);

    // Strip URL fragment and query.
    size_t cut = href.find_first_of("#?");
    if (cut != std::string::npos) href = href.substr(0, cut);
    if (href.empty()) return "";

    // A leading '/' means container-root-relative.
    std::string combined;
    if (href[0] == '/') combined = href.substr(1);
    else                combined = baseDir + href;

    std::vector<std::string> parts;
    size_t i = 0;
    while (i <= combined.size()) {
        size_t j = combined.find('/', i);
        if (j == std::string::npos) j = combined.size();
        std::string seg = combined.substr(i, j - i);
        if (seg == "..") {
            if (!parts.empty()) parts.pop_back();
        } else if (!seg.empty() && seg != ".") {
            parts.push_back(std::move(seg));
        }
        if (j == combined.size()) break;
        i = j + 1;
    }

    std::string out;
    for (size_t k = 0; k < parts.size(); ++k) {
        if (k) out.push_back('/');
        out += parts[k];
    }
    return out;
}

bool isFontPath(const std::string& path) {
    std::string l = path;
    std::transform(l.begin(), l.end(), l.begin(),
                   [](unsigned char c) { return (char)std::tolower(c); });
    return (l.size() > 4 && (l.rfind(".ttf") == l.size() - 4
                          || l.rfind(".otf") == l.size() - 4))
        || (l.size() > 5 && l.rfind(".woff") == l.size() - 5)
        || (l.size() > 6 && l.rfind(".woff2") == l.size() - 6);
}

void addEmbeddedAlias(EmbeddedFontData* f, const std::string& family) {
    std::string key = normalizeFamilyKey(family);
    if (key.empty()) return;
    if (std::find(f->familyKeys.begin(), f->familyKeys.end(), key)
            == f->familyKeys.end()) f->familyKeys.push_back(std::move(key));
}

int registerEmbeddedFont(Document* out, ZipReader* zip,
                         const std::string& zipPath,
                         const std::string& family, bool bold, Logger* log,
                         bool italic = false) {
    if (!out || !zip || zipPath.empty()) return -1;
    for (size_t i = 0; i < out->embeddedFonts.size(); ++i) {
        if (out->embeddedFonts[i].sourcePath == zipPath) {
            addEmbeddedAlias(&out->embeddedFonts[i], family);
            out->embeddedFonts[i].bold = out->embeddedFonts[i].bold || bold;
            out->embeddedFonts[i].italic = out->embeddedFonts[i].italic && italic;
            return (int)i;
        }
    }
    if (out->embeddedFonts.size() >= (size_t)kMaxEmbeddedFonts) {
        if (log) log->log(LogLevel::Warn, "epub",
                          "embedded font limit reached; ignoring extra face");
        return -1;
    }
    EmbeddedFontData f;
    if (!zip->read(zipPath, &f.bytes) || f.bytes.empty()) return -1;
    f.sourcePath = zipPath;
    f.bold = bold;
    f.italic = italic;
    addEmbeddedAlias(&f, family);
    addEmbeddedAlias(&f, fileStemKey(zipPath));
    out->embeddedFonts.push_back(std::move(f));
    if (log) {
        std::string msg = "embedded font: " + zipPath;
        if (!family.empty()) msg += " as " + family;
        log->log(LogLevel::Info, "epub", msg.c_str());
    }
    return (int)out->embeddedFonts.size() - 1;
}

void collectFamilyRefsLegacy(const std::string& css,
                             std::vector<std::string>* out) {
    std::string low = css;
    std::transform(low.begin(), low.end(), low.begin(),
                   [](unsigned char c) { return (char)std::tolower(c); });
    size_t pos = 0;
    while ((pos = low.find("font-family", pos)) != std::string::npos) {
        size_t colon = css.find(':', pos + 11);
        if (colon == std::string::npos) break;
        size_t end = css.find_first_of(";}", colon + 1);
        std::string value = css.substr(colon + 1,
            end == std::string::npos ? std::string::npos : end - colon - 1);
        size_t bang = value.find('!');
        if (bang != std::string::npos) value.resize(bang);
        auto names = splitFamilyList(value);
        out->insert(out->end(), names.begin(), names.end());
        pos = end == std::string::npos ? css.size() : end + 1;
    }
}

void registerFontsFromCss(const std::string& css, const std::string& baseDir,
                          const std::vector<std::string>& fontEntries,
                          Document* out, ZipReader* zip, Logger* log) {
    std::vector<FontFaceDecl> faces;
    collectFontFaces(css, &faces);
    // The legacy layout has no italic slot (<em> uses synthetic oblique) and
    // FamilyFontSlots keys only on bold, so an italic face registered under
    // the family name would replace the upright one and set the whole book in
    // italic. Register upright faces first; an italic face only stands in for
    // a family that declares no upright face at all.
    std::stable_partition(faces.begin(), faces.end(),
                          [](const FontFaceDecl& f) { return !f.italic; });
    std::vector<std::string> uprightFamilies;
    for (const auto& face : faces) {
        const std::string key = normalizeFamilyKey(face.family);
        if (!face.italic) {
            uprightFamilies.push_back(key);
        } else if (std::find(uprightFamilies.begin(), uprightFamilies.end(), key)
                       != uprightFamilies.end()) {
            continue;
        }
        for (const auto& url : face.urls) {
            std::string path = resolvePath(baseDir, url);
            auto it = std::find_if(fontEntries.begin(), fontEntries.end(),
                [&](const std::string& e) {
                    std::string a = e, b = path;
                    auto lower = [](unsigned char c) { return (char)std::tolower(c); };
                    std::transform(a.begin(), a.end(), a.begin(), lower);
                    std::transform(b.begin(), b.end(), b.begin(), lower);
                    return a == b;
                });
            if (it != fontEntries.end()) {
                registerEmbeddedFont(out, zip, *it, face.family,
                                     face.bold, log, face.italic);
                break;
            }
        }
    }

    // Sloppy EPUBs may put a font in the zip and reference its file-stem family
    // without declaring @font-face. Bind those names explicitly.
    std::vector<std::string> refs;
    collectFamilyRefsLegacy(css, &refs);
    for (const auto& family : refs) {
        const std::string key = normalizeFamilyKey(family);
        for (const auto& entry : fontEntries) {
            if (fileStemKey(entry) == key) {
                registerEmbeddedFont(out, zip, entry, family, false, log);
                break;
            }
        }
    }
}

bool readContainerOpfPath(ZipReader& zip, std::string* opfPath) {
    std::string xml;
    if (!zip.readText("META-INF/container.xml", &xml)) return false;
    pugi::xml_document doc;
    if (!doc.load_string(xml.c_str())) return false;
    auto rf = doc.select_node("//*[local-name()='rootfile']").node();
    if (!rf) return false;
    *opfPath = rf.attribute("full-path").as_string();
    return !opfPath->empty();
}

// Iterate children whose local name matches, ignoring any prefix.
std::vector<pugi::xml_node> childrenNamed(const pugi::xml_node& parent,
                                          const char* local) {
    std::vector<pugi::xml_node> out;
    for (auto c : parent.children()) {
        if (c.type() == pugi::node_element && nameEq(c, local))
            out.push_back(c);
    }
    return out;
}

void splitTargetHref(const std::string& href, std::string* path,
                     std::string* fragment) {
    if (path) *path = href;
    if (fragment) fragment->clear();
    const size_t hash = href.find('#');
    if (hash == std::string::npos) return;
    if (path) *path = href.substr(0, hash);
    if (fragment) *fragment = href.substr(hash + 1);
}

std::string nodeTextRecursive(const pugi::xml_node& node) {
    std::string out;
    for (auto c : node.children()) {
        if (c.type() == pugi::node_pcdata || c.type() == pugi::node_cdata)
            out += c.value();
        else if (c.type() == pugi::node_element)
            out += nodeTextRecursive(c);
    }
    return trim(collapseWhitespaceText(out));
}

void appendEpubToc(Document* out, const std::string& title,
                   const std::string& href, int level,
                   const std::string& navPath,
                   const std::map<std::string, int>& spineByPath) {
    if (!out || title.empty() || href.empty()) return;
    std::string relPath, fragment;
    splitTargetHref(urlDecode(href), &relPath, &fragment);
    const std::string target = resolvePath(parentPath(navPath), relPath);
    if (target.empty()) return;
    Document::EpubTocEntry entry;
    entry.title = title;
    entry.level = std::max(1, level);
    entry.targetPath = target;
    entry.fragment = fragment;
    auto it = spineByPath.find(target);
    if (it != spineByPath.end()) entry.sourceSpineIndex = it->second;
    out->epubToc.push_back(std::move(entry));
}

void collectNavList(const pugi::xml_node& list, int level,
                    const std::string& navPath, Document* out,
                    const std::map<std::string, int>& spineByPath) {
    for (auto li : list.children()) {
        if (li.type() != pugi::node_element || !nameEq(li, "li")) continue;
        auto a = li.select_node("./*[local-name()='a']").node();
        if (a) {
            appendEpubToc(out, nodeTextRecursive(a),
                          a.attribute("href").as_string(), level,
                          navPath, spineByPath);
        }
        auto nested = li.select_node("./*[local-name()='ol']").node();
        if (nested) collectNavList(nested, level + 1, navPath, out,
                                   spineByPath);
    }
}

void parseEpub3Nav(const std::string& rawXml, const std::string& navPath,
                  Document* out, const std::map<std::string, int>& spineByPath,
                  Logger* log) {
    pugi::xml_document nav;
    const std::string xml = expandHtmlEntities(rawXml);
    if (!nav.load_string(xml.c_str(), pugi::parse_default)) {
        if (log) log->log(LogLevel::Warn, "epub", "EPUB nav parse failed");
        return;
    }
    pugi::xml_node selected;
    for (auto n : nav.select_nodes("//*[local-name()='nav']")) {
        const auto node = n.node();
        const std::string type = node.attribute("epub:type").as_string();
        if (type.find("toc") != std::string::npos) {
            selected = node;
            break;
        }
        if (!selected) selected = node;
    }
    if (!selected) return;
    auto list = selected.select_node("./*[local-name()='ol']").node();
    if (!list) list = selected.select_node(".//*[local-name()='ol']").node();
    if (list) collectNavList(list, 1, navPath, out, spineByPath);
}

void collectNcxPoints(const pugi::xml_node& map, int level,
                      const std::string& ncxPath, Document* out,
                      const std::map<std::string, int>& spineByPath) {
    for (auto point : map.children()) {
        if (point.type() != pugi::node_element || !nameEq(point, "navPoint"))
            continue;
        auto label = point.select_node("./*[local-name()='navLabel']").node();
        auto text = label ? label.select_node(".//*[local-name()='text']").node()
                          : pugi::xml_node{};
        auto content = point.select_node("./*[local-name()='content']").node();
        if (text && content)
            appendEpubToc(out, nodeTextRecursive(text),
                          content.attribute("src").as_string(), level,
                          ncxPath, spineByPath);
        auto nested = point.select_node("./*[local-name()='navPoint']").node();
        if (nested) collectNcxPoints(point, level + 1, ncxPath, out,
                                     spineByPath);
    }
}

void parseEpubNcx(const std::string& rawXml, const std::string& ncxPath,
                  Document* out, const std::map<std::string, int>& spineByPath,
                  Logger* log) {
    pugi::xml_document ncx;
    if (!ncx.load_string(rawXml.c_str(), pugi::parse_default)) {
        if (log) log->log(LogLevel::Warn, "epub", "EPUB NCX parse failed");
        return;
    }
    auto map = ncx.select_node("//*[local-name()='navMap']").node();
    if (map) collectNcxPoints(map, 1, ncxPath, out, spineByPath);
}

}  // namespace

bool epubContainsMath(const std::filesystem::path& path) {
    ZipReader zip;
    if (!zip.open(path)) return false;
    for (const auto& name : zip.entries()) {
        if (currentJobCancelled()) return false;
        const size_t dot = name.rfind('.');
        if (dot == std::string::npos) continue;
        std::string ext = name.substr(dot);
        for (char& c : ext) c = (char)std::tolower((unsigned char)c);
        if (ext != ".xhtml" && ext != ".html" && ext != ".htm" && ext != ".xml") continue;
        std::string page;
        if (!zip.readText(name, &page)) continue;
        if (page.find("<math") != std::string::npos || page.find(":math") != std::string::npos ||
            page.find("math/tex") != std::string::npos || page.find("data-tex=") != std::string::npos ||
            page.find("data-latex=") != std::string::npos) return true;
        for (size_t i = 0; (i = page.find_first_of("$\\", i)) != std::string::npos; ++i) {
            if (currentJobCancelled()) return false;
            size_t delimiter = 0;
            if (mathEnd(page, i, &delimiter) != std::string::npos) return true;
        }
    }
    return false;
}

bool parseEpub(const std::filesystem::path& path, Document* out, Logger* log,
               EpubPreview* preview) {
    const bool scoped = preview && (preview->indexOnly || !preview->chapter.empty());
    auto* imagePaths = preview ? &preview->imagePaths : nullptr;
    if (preview) {
        preview->partial = false;
        imagePaths->clear();
    }
    if (!out) return false;
    ZipReader zip;
    if (!zip.open(path)) {
        if (log) log->log(LogLevel::Error, "epub", "cannot open epub");
        return false;
    }

    std::string opfPath;
    if (!readContainerOpfPath(zip, &opfPath)) {
        if (log) log->log(LogLevel::Error, "epub", "container.xml missing or unreadable");
        return false;
    }
    std::string opfXml;
    if (!zip.readText(opfPath, &opfXml)) {
        if (log) log->log(LogLevel::Error, "epub", "OPF unreadable");
        return false;
    }

    pugi::xml_document opfDoc;
    if (!opfDoc.load_string(opfXml.c_str())) {
        if (log) log->log(LogLevel::Error, "epub", "OPF parse failed");
        return false;
    }

    // Metadata
    auto md = opfDoc.select_node("//*[local-name()='metadata']").node();
    if (md) {
        for (auto t : md.children()) {
            std::string nm = t.name();
            if (nm.find("title") != std::string::npos && out->title.empty()) {
                out->title = trim(t.text().as_string());
            } else if (nm.find("creator") != std::string::npos && out->author.empty()) {
                out->author = trim(t.text().as_string());
            }
        }
    }

    // Actual font entries are authoritative. OPF manifests in real-world EPUBs
    // commonly contain stale font records whose files are absent.
    std::vector<std::string> fontEntries;
    for (const auto& e : zip.entries())
        if (isFontPath(e)) fontEntries.push_back(e);

    // The manifest inventories resources. Only stylesheets linked by a
    // chapter participate in its cascade (see appendHtmlToDocument).
    // Keep the font pre-scan for books with separate font declarations.
    std::string opfDir = parentPath(opfPath);
    std::map<std::string, std::string> idToHref;
    std::string navPath;
    if (auto man = opfDoc.select_node("//*[local-name()='manifest']").node()) {
        for (auto item : childrenNamed(man, "item")) {
            std::string id    = item.attribute("id").as_string();
            std::string href  = item.attribute("href").as_string();
            std::string media = item.attribute("media-type").as_string();
            if (id.empty() || href.empty()) continue;
            // Read the nav property in this pass. A separate XPath lookup per
            // asset makes the manifest scan quadratic for illustrated books.
            if (navPath.empty()) {
                std::istringstream props(item.attribute("properties").as_string());
                for (std::string prop; props >> prop;)
                    if (prop == "nav") navPath = resolvePath(opfDir, href);
            }
            bool isCss = media == "text/css"
                || (href.size() > 4
                    && href.compare(href.size() - 4, 4, ".css") == 0);
            if (currentJobCancelled()) return false;
            if (isCss && !scoped) {
                std::string cssText;
                std::string cssPath = resolvePath(opfDir, href);
                if (!cssPath.empty() && zip.readText(cssPath, &cssText)) {
                    registerFontsFromCss(cssText, parentPath(cssPath), fontEntries,
                                         out, &zip, log);
                }
            }
            idToHref.emplace(std::move(id), std::move(href));
        }
    }
    // The cover page is very often marked linear="no" (Calibre and Kindle
    // exports both do it) even though every reader still shows it. Identify it
    // from <guide><reference type="cover"> and <meta name="cover"> so the
    // non-linear skip below can make an exception for it.
    std::string coverHref, coverId;
    if (auto guide = opfDoc.select_node("//*[local-name()='guide']").node()) {
        for (auto ref : childrenNamed(guide, "reference")) {
            std::string type = ref.attribute("type").as_string();
            if (type.find("cover") != std::string::npos) {
                coverHref = resolvePath(opfDir, ref.attribute("href").as_string());
                break;
            }
        }
    }
    if (md) {
        for (auto t : childrenNamed(md, "meta")) {
            if (std::strcmp(t.attribute("name").as_string(), "cover") == 0) {
                coverId = t.attribute("content").as_string();
                break;
            }
        }
    }

    // Spine: order of itemrefs.
    auto spine = opfDoc.select_node("//*[local-name()='spine']").node();
    if (!spine) {
        if (log) log->log(LogLevel::Warn, "epub", "OPF has no spine");
        return true;  // empty doc, no content
    }
    bool firstItemref = true;
    std::vector<std::string> spinePaths;
    EpubFootnoteStats footnotes;
    for (auto ir : childrenNamed(spine, "itemref")) {
        // Cancelled job: stop reading chapters, the pipeline discards the
        // partial document.
        if (currentJobCancelled()) break;
        std::string idref = ir.attribute("idref").as_string();

        // Is this the cover page? Match by guide href, by the meta cover id,
        // or by being the very first spine entry (the usual cover slot).
        auto href_it = idToHref.find(idref);
        bool isCover = false;
        if (href_it != idToHref.end()) {
            std::string resolved = resolvePath(opfDir, href_it->second);
            isCover = (!coverHref.empty() && resolved == coverHref)
                   || (!coverId.empty() && idref == coverId);
        }

        // linear="no" marks non-linear content (copyright pages, note
        // collections, ad pages): reachable only by explicit link, and not
        // part of the reading flow. The cover is the standard exception.
        const char* linear = ir.attribute("linear").as_string();
        bool nonLinear = linear && (std::strcmp(linear, "no") == 0
                                    || std::strcmp(linear, "No") == 0
                                    || std::strcmp(linear, "NO") == 0);
        if (nonLinear && !(isCover && firstItemref)) {
            firstItemref = false;
            continue;
        }
        firstItemref = false;

        if (href_it == idToHref.end()) continue;

        // Resolve (and URL-decode / strip fragment) against the OPF dir.
        std::string docPath = resolvePath(opfDir, href_it->second);
        if (docPath.empty()) continue;

        if (!zip.contains(docPath)) continue;
        if (preview && preview->opening && spinePaths.size() >= 8) {
            preview->partial = true;
            break;
        }
        spinePaths.push_back(std::move(docPath));
    }
    if (currentJobCancelled()) return false;

    // EPUB 3 stores the navigable table of contents in the manifest item's
    // properties="nav" XHTML file. EPUB 2 uses spine@toc and an NCX file.
    // Read both formats so image-only chapters still receive real bookmarks.
    std::map<std::string, int> spineByPath;
    for (size_t i = 0; i < spinePaths.size(); ++i)
        spineByPath.emplace(spinePaths[i], (int)i);
    if (!navPath.empty()) {
        std::string navXml;
        if (zip.readText(navPath, &navXml))
            parseEpub3Nav(navXml, navPath, out, spineByPath, log);
    }
    // Books carrying both read the NCX only when the nav gave nothing;
    // reading both duplicated every bookmark.
    const std::string tocId = spine.attribute("toc").as_string();
    auto tocIt = idToHref.find(tocId);
    if (tocIt != idToHref.end() && out->epubToc.empty()) {
        const std::string ncxPath = resolvePath(opfDir, tocIt->second);
        std::string ncxXml;
        if (zip.readText(ncxPath, &ncxXml))
            parseEpubNcx(ncxXml, ncxPath, out, spineByPath, log);
    }
    if (log && !out->epubToc.empty()) {
        char msg[96];
        std::snprintf(msg, sizeof(msg), "EPUB navigation entries: %zu",
                      out->epubToc.size());
        log->log(LogLevel::Info, "epub", msg);
    }
    if (preview && preview->indexOnly) return !currentJobCancelled();

    int first = 0, end = (int)spinePaths.size();
    if (scoped) {
        // A chapter may span several files or share both boundaries with other chapters.
        // Read the following spine file only if its first anchor ends this chapter.
        bool found = preview->chapter == "front";
        for (size_t i = 0; i < out->epubToc.size(); ++i) {
            const auto& entry = out->epubToc[i];
            if (entry.sourceSpineIndex < 0) continue;
            if (!found) {
                if (out->epubTarget(i) != preview->chapter) continue;
                first = entry.sourceSpineIndex;
                found = true;
            } else if (entry.sourceSpineIndex >= first) {
                end = std::max(first + 1, entry.sourceSpineIndex + (entry.fragment.empty() ? 0 : 1));
                break;
            }
        }
        if (!found) return false;
    }
    for (int sourceSpineIndex = first; sourceSpineIndex < end; ++sourceSpineIndex) {
        if (currentJobCancelled()) return false;
        const auto& docPath = spinePaths[sourceSpineIndex];
        std::string xhtml;
        if (!zip.readText(docPath, &xhtml)) {
            if (log) log->log(LogLevel::Warn, "epub", ("missing spine entry: " + docPath).c_str());
            continue;
        }
        const auto docDir = parentPath(docPath);
        HtmlToDocContext ctx{docPath, sourceSpineIndex, log, nullptr, &footnotes};
        // Match MuPDF: the resolved reader margins already define the page box.
        ctx.useBodyPageMargins = false;
        ctx.deferImages = imagePaths != nullptr;
        ctx.readImage = [&](const auto& src, auto* data) {
            auto name = resolvePath(docDir, src);
            if (!imagePaths) return zip.read(name, data);
            if (!zip.contains(name)) return false;
            imagePaths->push_back(std::move(name));
            return true;
        };
        ctx.readCss = [&](const auto& src, auto* data) {
            return zip.readText(resolvePath(docDir, src), data);
        };
        ctx.registerFonts = [&](const auto& css, const auto& href) {
            if (scoped) return;
            const auto base = href.empty() ? docDir : parentPath(resolvePath(docDir, href));
            registerFontsFromCss(css, base, fontEntries, out, &zip, log);
        };
        const size_t blocksBefore = out->blocks.size();
        appendHtmlToDocument(xhtml, ctx, out);
        for (size_t bi = blocksBefore; bi < out->blocks.size(); ++bi) {
            if (currentJobCancelled()) return false;
            auto& block = out->blocks[bi];
            // Match the reader CSS in the MuPDF path. Body paragraphs follow
            // the chosen spacing, while headings and quotes retain their gaps.
            if (block.kind == BlockKind::Paragraph && block.quoteDepth == 0) {
                block.cssLineHeightMul = -1;
                block.cssMarginTopEm = block.cssMarginBottomEm = -1;
            }
            for (auto& run : block.runs) {
                if (run.linkTarget.empty()) continue;
                if (run.linkTarget.rfind(docPath + "#", 0) == 0) {
                    run.linkTarget = urlDecode(run.linkTarget);
                    continue;
                }
                const std::string raw = urlDecode(run.linkTarget);
                const bool external = raw.find("://") != std::string::npos
                                   || raw.rfind("mailto:", 0) == 0
                                   || raw.rfind("tel:", 0) == 0;
                if (external) continue;
                std::string relPath, fragment;
                splitTargetHref(raw, &relPath, &fragment);
                const std::string target = relPath.empty()
                    ? docPath : resolvePath(parentPath(docPath), relPath);
                if (!target.empty()) {
                    run.linkTarget = target;
                    if (!fragment.empty()) run.linkTarget += "#" + fragment;
                }
            }
        }

    }
    if (log && (footnotes.moved > 0 || footnotes.unresolved > 0)) {
        char msg[120];
        std::snprintf(msg, sizeof(msg), "footnotes: %d moved, %d unresolved references, %d orphans",
                      footnotes.moved, footnotes.unresolved, footnotes.orphans);
        log->log(LogLevel::Info, "epub", msg);
    }

    // Books converted from plain text (common for Chinese web novels and
    // Gutenberg's CJK texts) carry chapter titles as bare <p>第一回…</p>.
    // When such paragraphs outnumber the real headings (a title page and a
    // licence <h2> do not count for much), promote them by the TXT chapter
    // rule — at least three, so a stray match is ignored.
    {
        size_t headings = 0;
        std::vector<std::pair<size_t, int>> candidates;
        for (size_t bi = 0; bi < out->blocks.size(); ++bi) {
            const Block& b = out->blocks[bi];
            if (b.kind == BlockKind::Heading) { ++headings; continue; }
            if (b.kind != BlockKind::Paragraph || b.quoteDepth > 0) continue;
            std::string flat;
            for (const auto& r : b.runs) {
                if (r.kind == InlineKind::LineBreak) break;
                flat += r.text;
            }
            if (flat.size() > 160) continue;
            if (const int lvl = plainTextChapterLevel(flat)) candidates.emplace_back(bi, lvl);
        }
        if (candidates.size() >= 3 && candidates.size() > headings * 3) {
            for (const auto& c : candidates) {
                Block& b = out->blocks[c.first];
                b.kind = BlockKind::Heading;
                b.level = c.second;
            }
            if (log) {
                char msg[96];
                std::snprintf(msg, sizeof(msg),
                              "promoted %zu chapter-title paragraphs to headings",
                              candidates.size());
                log->log(LogLevel::Info, "epub", msg);
            }
        }
    }

    return true;
}

bool parseEpubComic(const std::filesystem::path& path, ComicDocument* doc, Logger* log,
                    bool allowEmpty) {
    if (!doc) return false;

    ZipReader zip;
    if (!zip.open(path)) {
        if (log) log->log(LogLevel::Error, "epub-comic", "failed to open EPUB");
        return false;
    }

    auto allEntries = zip.entries();
    std::vector<std::string> imageEntries;
    for (const auto& e : allEntries) {
        if (e.find("__MACOSX") != std::string::npos) continue;
        auto dot = e.rfind('.');
        if (dot == std::string::npos) continue;
        std::string ext;
        for (size_t i = dot; i < e.size(); ++i)
            ext.push_back((char)std::tolower((unsigned char)e[i]));
        if (ext == ".jpg" || ext == ".jpeg" || ext == ".png"
            || ext == ".gif" || ext == ".bmp" || ext == ".webp")
            imageEntries.push_back(e);
    }

    // Natural order, not lexicographic: page10.jpg must follow page2.jpg.
    std::sort(imageEntries.begin(), imageEntries.end(), natsort::less);

    doc->title = path.stem().u8string();
    doc->pages.reserve(imageEntries.size());

    for (const auto& entry : imageEntries) {
        if (currentJobCancelled()) return false;
        ComicPage page;
        if (!zip.read(entry, &page.data)) continue;
        page.filename = entry;
        doc->pages.push_back(std::move(page));
    }

    if (doc->pages.empty()) {
        if (allowEmpty) return true;
        if (log) log->log(LogLevel::Error, "epub-comic", "no images found");
        return false;
    }

    char buf[128];
    std::snprintf(buf, sizeof(buf), "extracted %zu images from EPUB", doc->pages.size());
    if (log) log->log(LogLevel::Info, "epub-comic", buf);
    return true;
}

}  // namespace docucraft
