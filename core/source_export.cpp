#include "util/cancel.h"
#include "source_export.h"
#include "parser/bilingual_inline.h"
#include <map>

#include <algorithm>
#include <cctype>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <set>
#include <system_error>

#include <nlohmann/json.hpp>

namespace docucraft {

namespace {

using nlohmann::json;

size_t codepointCount(const std::string& s) {
    size_t n = 0;
    for (unsigned char c : s) n += (c & 0xC0) != 0x80;
    return n;
}

std::string trimText(const std::string& s) {
    size_t a = 0, b = s.size();
    while (a < b && (s[a] == ' ' || s[a] == '\t' || s[a] == '\n' || s[a] == '\r')) ++a;
    while (b > a && (s[b - 1] == ' ' || s[b - 1] == '\t' || s[b - 1] == '\n' || s[b - 1] == '\r')) --b;
    return s.substr(a, b - a);
}

// First `limit` codepoints of s.
std::string prefixCodepoints(const std::string& s, size_t limit) {
    size_t i = 0, n = 0;
    while (i < s.size() && n < limit) {
        ++i;
        while (i < s.size() && ((unsigned char)s[i] & 0xC0) == 0x80) ++i;
        ++n;
    }
    return s.substr(0, i);
}

// Letters and digits, ASCII lowercased; compares a bookmark title with the
// start of a block (same rule as the PDF outline mapping in pipeline/pipeline_utils.cpp).
std::string matchKey(const std::string& s, size_t limit) {
    std::string key;
    for (size_t i = 0; i < s.size() && key.size() < limit;) {
        const unsigned char c = (unsigned char)s[i];
        const size_t len = c < 0x80 ? 1 : (c >> 5) == 0x6 ? 2 : (c >> 4) == 0xE ? 3 : 4;
        if (c < 0x80) {
            if (std::isalnum(c)) key.push_back((char)std::tolower(c));
        } else {
            const bool punct = (c == 0xE2 && i + 1 < s.size() && (unsigned char)s[i + 1] < 0x82)
                || (c == 0xE3 && i + 1 < s.size() && (unsigned char)s[i + 1] == 0x80)
                || (c == 0xEF && i + 1 < s.size() && (unsigned char)s[i + 1] == 0xBC);
            if (!punct) key.append(s, i, std::min(len, s.size() - i));
        }
        i += len;
    }
    return key;
}

std::string kindName(const Block& b) {
    switch (b.kind) {
        case BlockKind::Paragraph:     return "p";
        case BlockKind::Heading:       return "h" + std::to_string(std::clamp(b.level, 1, 6));
        case BlockKind::UnorderedItem: return "li";
        case BlockKind::OrderedItem:   return "oli";
        case BlockKind::CodeBlock:     return "code";
        case BlockKind::MathBlock:     return "math";
        case BlockKind::ThematicBreak: return "hr";
        case BlockKind::PageBreak:     return "pagebreak";
        case BlockKind::Blockquote:    return "quote";
        case BlockKind::Image:         return "image";
        case BlockKind::Table:         return "table";
    }
    return "p";
}

// List items carry their marker ("• ", "12. ") as the first run.
bool hasListMarker(const Block& b) {
    if (b.kind != BlockKind::OrderedItem && b.kind != BlockKind::UnorderedItem) return false;
    if (b.runs.empty() || b.runs[0].kind == InlineKind::LineBreak) return false;
    const std::string& m = b.runs[0].text;
    return !m.empty() && m.size() <= 8 && m.back() == ' ';
}

std::string blockText(const Block& b) {
    return runsPlainText(b.runs, hasListMarker(b) ? 1 : 0);
}

}  // namespace

// Section ranges are inclusive and contain all descendants. Each block
// still names its closest section, so existing per-block readers work.
std::vector<SourceSection> buildSourceSections(const Document& doc, int pages) {
    const int n = (int)doc.blocks.size();
    std::vector<SourceSection> starts;
    std::map<int, std::vector<int>> onPage;
    std::map<std::string, int> paths;
    std::map<std::pair<std::string, std::string>, int> anchors;
    if (!doc.importedOutline.empty() || !doc.epubToc.empty()) {
        for (int bi = 0; bi < n; ++bi) {
            if (currentJobCancelled()) return {};
            const auto& b = doc.blocks[bi];
            if (b.sourceSpineIndex >= 0) onPage[b.sourceSpineIndex].push_back(bi);
            if (b.sourcePath.empty()) continue;
            paths.emplace(b.sourcePath, bi);
            for (const auto& id : b.anchorIds) anchors.emplace(std::make_pair(b.sourcePath, id), bi);
        }
    }

    for (const auto& e : doc.importedOutline) {
        if (currentJobCancelled()) return {};
        auto page = onPage.lower_bound(e.pageIndex0);
        if (page == onPage.end()) continue;
        int start = page->second.front();
        const auto key = matchKey(e.title, 96);
        if (page->first == e.pageIndex0 && !key.empty()) {
            int prefix = -1;
            for (int bi : page->second) {
                const auto& b = doc.blocks[bi];
                const auto candidate = matchKey(blockText(b), 96);
                if (candidate == key) { start = bi; prefix = -1; break; }
                if (prefix < 0 && candidate.size() >= 4 && key.compare(0, candidate.size(), candidate) == 0)
                    prefix = bi;
            }
            if (prefix >= 0) start = prefix;
        }
        starts.push_back({trimText(e.title), std::max(1, e.level), start});
    }
    if (starts.empty()) {
        for (size_t i = 0; i < doc.epubToc.size(); ++i) {
            const auto& e = doc.epubToc[i];
            if (currentJobCancelled()) return {};
            int start = -1;
            auto id = anchors.find({e.targetPath, e.fragment});
            auto path = paths.find(e.targetPath);
            auto page = onPage.find(e.sourceSpineIndex);
            if (!e.fragment.empty() && id != anchors.end()) start = id->second;
            else if (path != paths.end()) start = path->second;
            else if (page != onPage.end()) start = page->second.front();
            if (start >= 0) starts.push_back({trimText(e.title), std::max(1, e.level), start, -1, (int)i});
        }
    }
    if (starts.empty()) {
        for (int bi = 0; bi < n; ++bi) {
            const Block& b = doc.blocks[bi];
            if (b.kind == BlockKind::Heading)
                starts.push_back({trimText(blockText(b)), std::max(1, b.level), bi});
        }
    }
    if (starts.empty() && pages > 20) {
        int nextPage = 0;
        for (int bi = 0; bi < n; ++bi) {
            const int p = doc.blocks[bi].sourceSpineIndex;
            if (p < nextPage) continue;
            starts.push_back({{}, 1, bi});
            nextPage = (p / 20 + 1) * 20;
        }
    }
    if (starts.empty()) {
        size_t chars = 0;
        for (int bi = 0; bi < n; ++bi) {
            if (bi == 0 || chars >= 20000) {
                starts.push_back({{}, 1, bi});
                chars = 0;
            }
            chars += codepointCount(blockText(doc.blocks[bi]));
        }
    }
    std::stable_sort(starts.begin(), starts.end(),
                     [](const SourceSection& a, const SourceSection& b) { return a.firstBlock < b.firstBlock; });
    if (!starts.empty() && starts.front().firstBlock != 0)
        starts.insert(starts.begin(), SourceSection{});
    std::vector<size_t> stack;
    for (size_t i = 0; i < starts.size(); ++i) {
        auto& s = starts[i];
        while (!stack.empty() && starts[stack.back()].level >= s.level) {
            auto& prev = starts[stack.back()];
            prev.lastBlock = std::max(prev.firstBlock, s.firstBlock - 1);
            stack.pop_back();
        }
        s.lastBlock = n - 1;
        stack.push_back(i);
    }
    return starts;
}

namespace {

bool writeFileAtomic(const std::filesystem::path& path, const void* data, size_t size) {
    std::filesystem::path tmp = path;
    tmp += ".tmp";
    {
        std::ofstream f(tmp, std::ios::binary | std::ios::trunc);
        if (!f) return false;
        f.write(static_cast<const char*>(data), (std::streamsize)size);
        f.close();
        if (!f) return false;
    }
    std::error_code ec;
    std::filesystem::rename(tmp, path, ec);
    if (ec) {
        std::filesystem::remove(tmp, ec);
        return false;
    }
    return true;
}

// Last codepoint of s, skipping trailing spaces and closing quotes/brackets.
uint32_t lastSentenceCodepoint(const std::string& s) {
    size_t end = s.size();
    while (end > 0) {
        size_t start = end - 1;
        while (start > 0 && ((unsigned char)s[start] & 0xC0) == 0x80) --start;
        const unsigned char c0 = (unsigned char)s[start];
        uint32_t cp = c0;
        if (c0 >= 0xF0 && end - start >= 4)
            cp = ((c0 & 0x07u) << 18) | (((unsigned char)s[start + 1] & 0x3Fu) << 12) |
                 (((unsigned char)s[start + 2] & 0x3Fu) << 6) | ((unsigned char)s[start + 3] & 0x3Fu);
        else if (c0 >= 0xE0 && end - start >= 3)
            cp = ((c0 & 0x0Fu) << 12) | (((unsigned char)s[start + 1] & 0x3Fu) << 6) |
                 ((unsigned char)s[start + 2] & 0x3Fu);
        else if (c0 >= 0xC0 && end - start >= 2)
            cp = ((c0 & 0x1Fu) << 6) | ((unsigned char)s[start + 1] & 0x3Fu);
        const bool skip = cp == ' ' || cp == '\n' || cp == '"' || cp == '\'' || cp == ')' ||
                          cp == ']' || cp == 0x201D || cp == 0x2019 || cp == 0x300D ||
                          cp == 0x300F || cp == 0xFF09;
        if (!skip) return cp;
        end = start;
    }
    return 0;
}

}  // namespace

void joinSplitParagraphs(Document* doc) {
    std::vector<Block>& blocks = doc->blocks;
    if (blocks.size() < 2) return;
    std::vector<Block> out;
    out.reserve(blocks.size());
    for (auto& b : blocks) {
        if (!out.empty() && b.kind == BlockKind::Paragraph && out.back().kind == BlockKind::Paragraph &&
            b.quoteDepth == out.back().quoteDepth && b.boxId == out.back().boxId) {
            const std::string prev = runsPlainText(out.back().runs);
            const std::string next = trimText(runsPlainText(b.runs));
            const uint32_t last = lastSentenceCodepoint(prev);
            const bool ends = last == '.' || last == '!' || last == '?' || last == ':' ||
                              last == ';' || last == 0x2026 || last == 0x3002 || last == 0xFF01 ||
                              last == 0xFF1F || last == 0xFF1A || last == 0xFF1B;
            const unsigned char first = next.empty() ? 0 : (unsigned char)next[0];
            if (last != 0 && !ends && first >= 'a' && first <= 'z') {
                std::vector<InlineRun>& runs = out.back().runs;
                while (!runs.empty() && runs.back().kind == InlineKind::LineBreak) runs.pop_back();
                const bool hyphen = !prev.empty() && prev.back() == '-' &&
                                    (prev.size() < 2 || prev[prev.size() - 2] != '-');
                if (!hyphen) runs.push_back(InlineRun{InlineKind::Text, " ", 0});
                for (auto& r : b.runs) runs.push_back(std::move(r));
                for (auto& id : b.anchorIds) out.back().anchorIds.push_back(std::move(id));
                continue;
            }
        }
        out.push_back(std::move(b));
    }
    blocks = std::move(out);
}

std::string runsPlainText(const std::vector<InlineRun>& runs, size_t first) {
    std::string s;
    for (size_t i = first; i < runs.size(); ++i) {
        const InlineRun& r = runs[i];
        if (r.kind == InlineKind::LineBreak) s.push_back('\n');
        else if (r.kind != InlineKind::Ruby) s += r.text;
    }
    return s;
}

const char* imageFileExtension(const std::vector<uint8_t>& b) {
    if (b.size() >= 3 && b[0] == 0xFF && b[1] == 0xD8) return "jpg";
    if (b.size() >= 8 && b[0] == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "png";
    if (b.size() >= 6 && b[0] == 'G' && b[1] == 'I' && b[2] == 'F') return "gif";
    if (b.size() >= 12 && std::memcmp(b.data(), "RIFF", 4) == 0 &&
        std::memcmp(b.data() + 8, "WEBP", 4) == 0) return "webp";
    if (b.size() >= 2 && b[0] == 'B' && b[1] == 'M') return "bmp";
    return "bin";
}

bool writeSourceExport(const Document& doc, const std::string& format,
                       const std::filesystem::path& outDir, Logger* log, bool indexOnly,
                       bool singleChapter) {
    std::error_code ec;
    std::filesystem::create_directories(outDir, ec);
    if (!std::filesystem::is_directory(outDir)) {
        if (log) log->log(LogLevel::Error, "extract", "cannot create output directory");
        return false;
    }

    int pages = 0;
    for (const auto& b : doc.blocks) pages = std::max(pages, b.sourceSpineIndex + 1);
    const std::vector<SourceSection> sections = buildSourceSections(doc, pages);
    if (currentJobCancelled()) return false;
    size_t section = 0;
    std::vector<size_t> cumulative{0};
    std::set<int> usedImages;
    json blocks = json::array();
    size_t totalChars = 0;
    for (size_t bi = 0; bi < doc.blocks.size(); ++bi) {
        const Block& b = doc.blocks[bi];
        if (currentJobCancelled()) return false;
        json o;
        o["i"] = (int)bi;
        o["kind"] = kindName(b);
        int chars = 0;
        if (b.kind == BlockKind::Image) {
            if (b.imageIndex >= 0 && b.imageIndex < (int)doc.images.size() &&
                !doc.images[b.imageIndex].rawBytes.empty()) {
                const auto& img = doc.images[b.imageIndex];
                o["image"] = "img_" + std::to_string(b.imageIndex) + "." + imageFileExtension(img.rawBytes);
                if (!img.altText.empty()) o["alt"] = img.altText;
                if (img.formula) {
                    o["formula"] = true;
                    if (!img.formulaText.empty()) o["formulaText"] = img.formulaText;
                }
                usedImages.insert(b.imageIndex);
            }
            o["fullPage"] = b.imageFullPage;
            o["inline"] = b.imageInline;
            if (b.inlineWithPrevious) o["inlineWithPrevious"] = true;
            if (b.inlineWithNext) o["inlineWithNext"] = true;
        } else if (b.kind == BlockKind::Table) {
            json rows = json::array(), spans = json::array();
            for (const auto& row : b.rows) {
                json r = json::array(), s = json::array();
                for (const auto& cell : row.cells) {
                    const std::string t = trimText(runsPlainText(cell.runs));
                    chars += (int)codepointCount(t);
                    r.push_back(trimText(encodeBilingualRuns(cell.runs)));
                    s.push_back(json::array({cell.colspan, cell.rowspan, cell.isHeader ? 1 : 0}));
                }
                rows.push_back(std::move(r));
                spans.push_back(std::move(s));
            }
            o["rows"] = std::move(rows);
            o["spans"] = std::move(spans);
        } else if (b.kind != BlockKind::ThematicBreak && b.kind != BlockKind::PageBreak) {
            const std::string text = b.kind == BlockKind::CodeBlock || b.kind == BlockKind::MathBlock
                                         ? runsPlainText(b.runs) : trimText(blockText(b));
            chars = (int)codepointCount(text);
            if (b.kind == BlockKind::CodeBlock) o["text"] = text;
            else if (b.kind == BlockKind::MathBlock)
                o["text"] = !b.runs.empty() && !b.runs[0].mathSource.empty() ? b.runs[0].mathSource : text;
            else o["text"] = trimText(encodeBilingualRuns(b.runs, hasListMarker(b) ? 1 : 0));
            if (hasListMarker(b)) o["marker"] = b.runs[0].text;
        }
        if (b.level != 0) o["level"] = b.level;
        if (b.listDepth != 0) o["listDepth"] = b.listDepth;
        if (b.quoteDepth != 0) o["quoteDepth"] = b.quoteDepth;
        if (b.sourceSpineIndex >= 0) o["sourcePage"] = b.sourceSpineIndex;
        while (section + 1 < sections.size() && sections[section + 1].firstBlock <= (int)bi) ++section;
        o["section"] = section;
        o["chars"] = chars;
        totalChars += (size_t)chars;
        cumulative.push_back(totalChars);
        blocks.push_back(std::move(o));
    }

    // Prefix counts and nearest usable blocks avoid rescanning subtrees
    // when nested bookmarks all cover the same long chapter.
    const int n = (int)doc.blocks.size();
    std::vector<int> pageAfter(n+1, n), pageBefore(n, -1), textAfter(n+1, n);
    for (int i = n-1; i >= 0; --i) {
        const auto& b = doc.blocks[i];
        pageAfter[i] = b.sourceSpineIndex >= 0 ? i : pageAfter[i+1];
        textAfter[i] = b.kind != BlockKind::CodeBlock && b.kind != BlockKind::MathBlock &&
                       !b.runs.empty() ? i : textAfter[i+1];
    }
    int previous = -1;
    for (int i = 0; i < n; ++i) {
        if (doc.blocks[i].sourceSpineIndex >= 0) previous = i;
        pageBefore[i] = previous;
    }
    json secs = json::array();
    if (indexOnly) {
        for (size_t i = 0; i < doc.epubToc.size(); ++i) {
            if (currentJobCancelled()) return false;
            const auto& e = doc.epubToc[i];
            if (e.sourceSpineIndex < 0) continue;
            if (secs.empty() && e.sourceSpineIndex > 0)
                secs.push_back({{"title", ""}, {"level", 1}, {"target", "front"}});
            secs.push_back({{"title", e.title}, {"level", e.level}, {"target", doc.epubTarget(i)}});
        }
    }
    for (const auto& s : sections) {
        json o;
        if (format == "epub" && s.tocIndex >= 0) o["target"] = doc.epubTarget(s.tocIndex);
        else if (format == "epub" && !doc.epubToc.empty() && s.firstBlock == 0 && s.title.empty())
            o["target"] = "front";
        o["title"] = s.title;
        o["level"] = s.level;
        o["firstBlock"] = s.firstBlock;
        o["lastBlock"] = s.lastBlock;
        if (currentJobCancelled()) return false;
        const int first = pageAfter[s.firstBlock], last = pageBefore[s.lastBlock];
        o["firstPage"] = first <= last ? doc.blocks[first].sourceSpineIndex : -1;
        o["lastPage"] = first <= last ? doc.blocks[last].sourceSpineIndex : -1;
        o["chars"] = cumulative[s.lastBlock+1] - cumulative[s.firstBlock];
        const int t = textAfter[s.firstBlock];
        o["preview"] = t <= s.lastBlock ? prefixCodepoints(trimText(blockText(doc.blocks[t])), 40) : "";
        secs.push_back(std::move(o));
    }

    for (int idx : usedImages) {
        if (currentJobCancelled()) return false;
        const auto& bytes = doc.images[idx].rawBytes;
        const std::filesystem::path p =
            outDir / ("img_" + std::to_string(idx) + "." + imageFileExtension(bytes));
        if (!writeFileAtomic(p, bytes.data(), bytes.size())) {
            if (log) log->log(LogLevel::Error, "extract", "image write failed");
            return false;
        }
    }

    json root;
    root["version"] = 1;
    if (indexOnly) root["indexOnly"] = true;
    if (singleChapter) root["singleChapter"] = true;
    root["title"] = doc.title;
    root["author"] = doc.author;
    root["format"] = format;
    root["pages"] = pages;
    root["chars"] = totalChars;
    root["blocks"] = std::move(blocks);
    root["sections"] = std::move(secs);
    const std::string text = root.dump(-1, ' ', false, json::error_handler_t::replace);
    if (!writeFileAtomic(outDir / "source.json", text.data(), text.size())) {
        if (log) log->log(LogLevel::Error, "extract", "source.json write failed");
        return false;
    }
    if (log) {
        char msg[160];
        std::snprintf(msg, sizeof(msg), "extract: %zu blocks, %zu sections, %zu images, %zu chars, %d pages",
                      doc.blocks.size(), sections.size(), usedImages.size(), totalChars, pages);
        log->log(LogLevel::Info, "extract", msg);
    }
    return true;
}

}  // namespace docucraft
