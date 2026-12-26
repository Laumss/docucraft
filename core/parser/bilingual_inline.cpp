#include "bilingual_inline.h"
#include "flow_math.h"
#include "util/cancel.h"

#include <string_view>

namespace docucraft {
namespace {
using std::string;
using std::string_view;
constexpr string_view syntax = "\\*`[]$";
constexpr string_view targetSyntax = "\\()";

string escape(string_view s, string_view special) {
    string out;
    for (auto c : s) {
        if (special.find(c) != string_view::npos) out += '\\';
        out += c;
    }
    return out;
}

string literal(string_view s, string_view special) {
    string out;
    for (size_t i = 0; i < s.size(); ++i) {
        if (s[i] == '\\' && i + 1 < s.size() && special.find(s[i+1]) != string_view::npos) ++i;
        out += s[i];
    }
    return out;
}

size_t closing(const string& s, size_t p, string_view token, bool nested = false) {
    int depth = 0;
    for (; p < s.size(); ++p) {
        if (s[p] == '\\') { ++p; continue; }
        if (nested && s[p] == '(') { ++depth; continue; }
        if (s.compare(p, token.size(), token) == 0) {
            if (depth == 0) return p;
            --depth;
        }
    }
    return string::npos;
}

// Display math uses a separate block. In inline text \[ and \] are
// escaped literal brackets, including inside a link label.
size_t inlineMathEnd(const string& text, size_t pos, size_t* delimiter) {
    if (text[pos] != '$' && text.compare(pos, 2, "\\(") != 0) return string::npos;
    return mathEnd(text, pos, delimiter);
}

size_t labelEnd(const string& text, size_t pos) {
    while (pos < text.size()) {
        if (currentJobCancelled()) return string::npos;
        size_t delimiter = 0;
        const auto math = inlineMathEnd(text, pos, &delimiter);
        if (math != string::npos) { pos = math; continue; }
        if (text[pos] == '\\') { pos += 2; continue; }
        if (text[pos] == '`') {
            const auto end = closing(text, pos + 1, "`");
            if (end != string::npos) { pos = end + 1; continue; }
        }
        if (text.compare(pos, 2, "](") == 0) return pos;
        ++pos;
    }
    return string::npos;
}

void decodeLine(const string& text, std::vector<InlineRun>& runs, bool links) {
    string buf;
    auto flush = [&] {
        if (!buf.empty()) runs.push_back({InlineKind::Text, std::move(buf)});
        buf.clear();
    };
    for (size_t pos = 0; pos < text.size();) {
        if (currentJobCancelled()) return;
        const char c = text[pos];
        size_t delimiter = 0;
        const auto math = inlineMathEnd(text, pos, &delimiter);
        if (math != string::npos) {
            flush();
            appendDelimitedMath(text.substr(pos, math-pos), delimiter, runs);
            pos = math;
            continue;
        }
        if (c == '\\' && pos + 1 < text.size() && syntax.find(text[pos+1]) != string::npos) {
            buf += text[pos+1];
            pos += 2;
            continue;
        }
        if (links && c == '[') {
            const auto middle = labelEnd(text, pos+1);
            if (middle != string::npos && middle > pos+1) {
                const auto end = closing(text, middle+2, ")", true);
                if (end != string::npos && end > middle+2) {
                    flush();
                    const auto target = literal(string_view(text).substr(middle+2, end-middle-2), targetSyntax);
                    size_t first = runs.size();
                    decodeLine(text.substr(pos+1, middle-pos-1), runs, false);
                    for (size_t i = first; i < runs.size(); ++i) runs[i].linkTarget = target;
                    pos = end + 1;
                    continue;
                }
            }
        }
        if (c == '*' || c == '`') {
            const bool bold = c == '*' && text.compare(pos, 2, "**") == 0;
            const string_view token = bold ? "**" : c == '*' ? "*" : "`";
            const size_t start = pos + token.size();
            const size_t end = closing(text, start, token);
            if (end != string::npos && end > start) {
                flush();
                const auto kind = bold ? InlineKind::Strong : c == '*' ? InlineKind::Emphasis : InlineKind::Code;
                runs.push_back({kind, literal(string_view(text).substr(start, end-start), syntax)});
                pos = end + token.size();
            } else {
                buf += token;
                pos = start;
            }
            continue;
        }
        buf += c;
        ++pos;
    }
    flush();
}
}  // namespace

std::string encodeBilingualRuns(const std::vector<InlineRun>& runs, size_t first) {
    string out;
    string_view target;
    auto closeLink = [&]() {
        if (!target.empty()) out += "](" + escape(target, targetSyntax) + ")";
        target = {};
    };
    for (size_t i = first; i < runs.size(); ++i) {
        const auto& run = runs[i];
        if (run.kind == InlineKind::Ruby || run.mathContinuation) continue;
        if (run.kind == InlineKind::LineBreak) { closeLink(); out += '\n'; continue; }
        if (run.text.empty() && run.mathSource.empty()) continue;
        // One label can contain styled words and several shaped math
        // runs. Serialize its target once, outside the original formula.
        if (run.linkTarget != target) {
            closeLink();
            target = run.linkTarget;
            if (!target.empty()) out += '[';
        }
        if (!run.mathSource.empty()) { out += run.mathSource; continue; }
        string content = escape(run.text, syntax);
        if (run.kind == InlineKind::Strong) content = "**" + content + "**";
        if (run.kind == InlineKind::Emphasis) content = "*" + content + "*";
        if (run.kind == InlineKind::Code) content = "`" + content + "`";
        out += content;
    }
    closeLink();
    return out;
}

void decodeBilingualRuns(const std::string& text, std::vector<InlineRun>& runs) {
    for (size_t first = 0; first < text.size();) {
        size_t end = text.find('\n', first);
        auto line = text.substr(first, end - first);
        if (!line.empty() && line.back() == '\r') line.pop_back();
        decodeLine(line, runs, true);
        if (end == string::npos || currentJobCancelled()) return;
        if (end+1 < text.size()) runs.push_back({InlineKind::LineBreak, ""});
        first = end + 1;
    }
}
}  // namespace docucraft
