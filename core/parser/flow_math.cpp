#include "flow_math.h"
#include "util/cancel.h"

#include <algorithm>
#include <cctype>
#include <unordered_map>

namespace docucraft {
namespace {
std::pair<std::string, size_t> readTexGroup(const std::string& s, size_t start) {
    if (start >= s.size()) return {"", start};
    if (s[start] == '{') {
        int depth = 0;
        for (size_t i = start; i < s.size(); ++i) {
            if (s[i] == '\\') ++i;
            else if (s[i] == '{') ++depth;
            else if (s[i] == '}' && --depth == 0)
                return {s.substr(start + 1, i - start - 1), i + 1};
        }
        return {s.substr(start + 1), s.size()};
    }
    if (s[start] == '\\') {
        size_t i = start + 1;
        while (i < s.size() && std::isalpha((unsigned char)s[i])) ++i;
        if (i == start + 1 && i < s.size()) ++i;
        return {s.substr(start, i - start), i};
    }
    size_t len = 1;
    uint8_t c = (uint8_t)s[start];
    if ((c & 0xE0) == 0xC0) len = 2;
    else if ((c & 0xF0) == 0xE0) len = 3;
    else if ((c & 0xF8) == 0xF0) len = 4;
    len = std::min(len, s.size() - start);
    return {s.substr(start, len), start + len};
}

const std::unordered_map<std::string, std::string>& texSymbols() {
    static const std::unordered_map<std::string, std::string> k = {
        {"alpha","α"},{"beta","β"},{"gamma","γ"},{"delta","δ"},{"epsilon","ε"},
        {"zeta","ζ"},{"eta","η"},{"theta","θ"},{"iota","ι"},{"kappa","κ"},
        {"lambda","λ"},{"mu","μ"},{"nu","ν"},{"xi","ξ"},{"pi","π"},
        {"rho","ρ"},{"sigma","σ"},{"tau","τ"},{"phi","φ"},{"chi","χ"},
        {"psi","ψ"},{"omega","ω"},{"Gamma","Γ"},{"Delta","Δ"},{"Theta","Θ"},
        {"Lambda","Λ"},{"Xi","Ξ"},{"Pi","Π"},{"Sigma","Σ"},{"Phi","Φ"},
        {"Psi","Ψ"},{"Omega","Ω"},{"times","×"},{"cdot","·"},{"div","÷"},
        {"pm","±"},{"mp","∓"},{"leq","≤"},{"le","≤"},{"geq","≥"},{"ge","≥"},
        {"neq","≠"},{"ne","≠"},{"approx","≈"},{"equiv","≡"},{"sim","∼"},
        {"propto","∝"},{"infty","∞"},{"partial","∂"},{"nabla","∇"},{"sum","∑"},
        {"prod","∏"},{"int","∫"},{"oint","∮"},{"rightarrow","→"},{"to","→"},
        {"leftarrow","←"},{"Rightarrow","⇒"},{"Leftarrow","⇐"},{"leftrightarrow","↔"},
        {"Leftrightarrow","⇔"},{"in","∈"},{"notin","∉"},{"subset","⊂"},
        {"subseteq","⊆"},{"cup","∪"},{"cap","∩"},{"emptyset","∅"},{"forall","∀"},
        {"exists","∃"},{"land","∧"},{"lor","∨"},{"neg","¬"},{"oplus","⊕"},
        {"otimes","⊗"},{"angle","∠"},{"perp","⊥"},{"parallel","∥"},{"degree","°"},
        {"ldots","…"},{"cdots","⋯"},{"dots","…"},{"prime","′"},{"hbar","ℏ"},
        {"ell","ℓ"},{"Re","ℜ"},{"Im","ℑ"},{"quad","  "},{"qquad","    "},
        {";"," "},{","," "},{" "," "},{"left",""},{"right",""},
        {"displaystyle",""},{"limits",""},{"{","{"},{"}","}"},{"_","_"},
        {"%","%"},{"#","#"},{"$","$"},{"&","&"},
    };
    return k;
}

void appendInlineRun(std::vector<InlineRun>& runs, InlineKind kind,
                     const std::string& text) {
    if (text.empty()) return;
    if (!runs.empty() && runs.back().kind == kind
            && runs.back().cssFontRole == -1 && runs.back().cssFamilyKey[0] == 0) {
        runs.back().text += text;
    } else {
        runs.push_back(InlineRun{kind, text, 0});
    }
}

void appendTexRuns(const std::string& tex, std::vector<InlineRun>& runs,
                   InlineKind inherited = InlineKind::Text, int depth = 0) {
    if (depth >= 48) {
        appendInlineRun(runs, inherited, tex);
        return;
    }
    auto styledKind = [&](InlineKind requested) {
        return inherited == InlineKind::Superscript || inherited == InlineKind::Subscript
            ? inherited : requested;
    };
    size_t i = 0;
    while (i < tex.size()) {
        if (currentJobCancelled()) return;
        char c = tex[i];
        if (c == '\\') {
            size_t j = i + 1;
            while (j < tex.size() && std::isalpha((unsigned char)tex[j])) ++j;
            if (j == i + 1 && j < tex.size()) ++j;
            std::string cmd = tex.substr(i + 1, j - i - 1);
            if (cmd == "frac" || cmd == "dfrac" || cmd == "tfrac") {
                auto num = readTexGroup(tex, j);
                auto den = readTexGroup(tex, num.second);
                bool simple = num.first.size() <= 4 && den.first.size() <= 4
                           && num.first.find('\\') == std::string::npos
                           && den.first.find('\\') == std::string::npos;
                if (simple) {
                    appendTexRuns(num.first, runs, styledKind(InlineKind::Superscript), depth + 1);
                    appendInlineRun(runs, inherited, "⁄");
                    appendTexRuns(den.first, runs, styledKind(InlineKind::Subscript), depth + 1);
                } else {
                    appendInlineRun(runs, inherited, "(");
                    appendTexRuns(num.first, runs, inherited, depth + 1);
                    appendInlineRun(runs, inherited, ")⁄(");
                    appendTexRuns(den.first, runs, inherited, depth + 1);
                    appendInlineRun(runs, inherited, ")");
                }
                i = den.second;
                continue;
            }
            if (cmd == "sqrt") {
                auto arg = readTexGroup(tex, j);
                appendInlineRun(runs, inherited, "√(");
                appendTexRuns(arg.first, runs, inherited, depth + 1);
                appendInlineRun(runs, inherited, ")");
                i = arg.second;
                continue;
            }
            if (cmd == "text" || cmd == "mathrm" || cmd == "mathbf"
                    || cmd == "mathit" || cmd == "operatorname") {
                auto arg = readTexGroup(tex, j);
                InlineKind kind = inherited;
                if (cmd == "mathbf") kind = styledKind(InlineKind::Strong);
                else if (cmd == "mathit") kind = styledKind(InlineKind::Emphasis);
                appendTexRuns(arg.first, runs, kind, depth + 1);
                i = arg.second;
                continue;
            }
            if (cmd == "vec" || cmd == "hat" || cmd == "widehat" || cmd == "bar"
                    || cmd == "overline" || cmd == "dot" || cmd == "ddot"
                    || cmd == "tilde" || cmd == "widetilde" || cmd == "check"
                    || cmd == "breve") {
                auto arg = readTexGroup(tex, j);
                const char* mark = cmd == "vec" ? "⃗" :
                    (cmd == "hat" || cmd == "widehat") ? "̂" :
                    cmd == "bar" ? "̄" : cmd == "overline" ? "̅" :
                    cmd == "dot" ? "̇" : cmd == "ddot" ? "̈" :
                    cmd == "check" ? "̌" : cmd == "breve" ? "̆" : "̃";
                size_t p = 0;
                while (p < arg.first.size()) {
                    auto ch = readTexGroup(arg.first, p);
                    appendInlineRun(runs, inherited, ch.first + mark);
                    p = ch.second;
                }
                i = arg.second;
                continue;
            }
            auto symbol = texSymbols().find(cmd);
            appendInlineRun(runs, inherited,
                            symbol != texSymbols().end() ? symbol->second : "\\" + cmd);
            i = j;
            continue;
        }
        if (c == '^' || c == '_') {
            auto arg = readTexGroup(tex, i + 1);
            appendTexRuns(arg.first, runs,
                          c == '^' ? InlineKind::Superscript : InlineKind::Subscript, depth + 1);
            i = arg.second;
            continue;
        }
        if (c == '{' || c == '}') { ++i; continue; }
        auto ch = readTexGroup(tex, i);
        appendInlineRun(runs, inherited, ch.first);
        i = ch.second;
    }
}

}  // namespace

void appendMath(const std::string& tex, std::vector<InlineRun>& runs, const std::string& source,
                const std::string& linkTarget) {
    if (tex.empty()) return;
    std::vector<InlineRun> shaped;
    appendTexRuns(tex, shaped);
    if (shaped.empty()) shaped.push_back({InlineKind::Text, tex});
    shaped.front().mathSource = source.empty() ? tex : source;
    for (size_t i = 0; i < shaped.size(); ++i) {
        shaped[i].mathContinuation = i != 0;
        shaped[i].linkTarget = linkTarget;
        runs.push_back(std::move(shaped[i]));
    }
}

size_t mathEnd(const std::string& s, size_t start, size_t* delimiterSize) {
    const size_t missing = std::string::npos;
    if (start + 1 >= s.size()) return missing;
    const char* close = nullptr;
    if (s[start] == '$') close = s[start + 1] == '$' ? "$$" : "$";
    else if (s[start] == '\\' && s[start + 1] == '(') close = "\\)";
    else if (s[start] == '\\' && s[start + 1] == '[') close = "\\]";
    else return missing;
    size_t len = close[1] ? 2 : 1;
    if (len == 1 && std::isspace((unsigned char)s[start + 1])) return missing;
    for (size_t i = start + len; i < s.size(); ++i) {
        if (s[i] == '\n' && len == 1) break;
        if (s.compare(i, len, close) == 0) {
            if (i == start + len || (len == 1 &&
                (std::isspace((unsigned char)s[i-1]) ||
                 (i+1 < s.size() && std::isdigit((unsigned char)s[i+1]))))) break;
            *delimiterSize = len;
            return i + len;
        }
        if (s[i] == '\\') ++i;
    }
    return missing;
}

void appendDelimitedMath(const std::string& source, size_t delimiterSize,
                         std::vector<InlineRun>& runs, const std::string& linkTarget) {
    appendMath(source.substr(delimiterSize, source.size() - 2 * delimiterSize), runs, source, linkTarget);
}
void identifyMathImage(ImageData& image, bool mathRole, std::string tex) {
    const auto& alt = image.altText;
    size_t delim = 0;
    const bool delimited = !alt.empty() && mathEnd(alt, 0, &delim) == alt.size();
    image.formula = mathRole || delimited || !tex.empty();
    if (!image.formula) return;
    if (tex.empty()) {
        // A descriptive caption, e.g. "Figure 1", is not equation text.
        if (delimited || alt.find_first_of("=^_\\") != std::string::npos ||
            alt.find("√") != std::string::npos || alt.find("∫") != std::string::npos ||
            alt.find("∑") != std::string::npos) tex = alt;
    }
    if (!tex.empty() && mathEnd(tex, 0, &delim) == tex.size())
        tex = tex.substr(delim, tex.size() - 2 * delim);
    image.formulaText = std::move(tex);
}
}  // namespace docucraft
