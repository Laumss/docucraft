#include "html_normalizer.h"

#include <algorithm>
#include <cctype>
#include <map>
#include <string_view>
#include <vector>

#include "util/cancel.h"

namespace docucraft {
namespace {
using View = std::string_view;

// XHTML's five predefined entities and numeric references can pass through
// to pugixml. The other HTML 4 names become numeric character references.
void escape(std::string& out, View text, bool markup, bool attribute = false) {
    static const std::map<View, uint32_t> kEnts = {
        {"nbsp",0xA0},{"iexcl",0xA1},{"cent",0xA2},{"pound",0xA3},{"curren",0xA4},
        {"yen",0xA5},{"brvbar",0xA6},{"sect",0xA7},{"uml",0xA8},{"copy",0xA9},
        {"ordf",0xAA},{"laquo",0xAB},{"not",0xAC},{"shy",0xAD},{"reg",0xAE},
        {"macr",0xAF},{"deg",0xB0},{"plusmn",0xB1},{"sup2",0xB2},{"sup3",0xB3},
        {"acute",0xB4},{"micro",0xB5},{"para",0xB6},{"middot",0xB7},{"cedil",0xB8},
        {"sup1",0xB9},{"ordm",0xBA},{"raquo",0xBB},{"frac14",0xBC},{"frac12",0xBD},
        {"frac34",0xBE},{"iquest",0xBF},{"Agrave",0xC0},{"Aacute",0xC1},{"Acirc",0xC2},
        {"Atilde",0xC3},{"Auml",0xC4},{"Aring",0xC5},{"AElig",0xC6},{"Ccedil",0xC7},
        {"Egrave",0xC8},{"Eacute",0xC9},{"Ecirc",0xCA},{"Euml",0xCB},{"Igrave",0xCC},
        {"Iacute",0xCD},{"Icirc",0xCE},{"Iuml",0xCF},{"ETH",0xD0},{"Ntilde",0xD1},
        {"Ograve",0xD2},{"Oacute",0xD3},{"Ocirc",0xD4},{"Otilde",0xD5},{"Ouml",0xD6},
        {"times",0xD7},{"Oslash",0xD8},{"Ugrave",0xD9},{"Uacute",0xDA},{"Ucirc",0xDB},
        {"Uuml",0xDC},{"Yacute",0xDD},{"THORN",0xDE},{"szlig",0xDF},{"agrave",0xE0},
        {"aacute",0xE1},{"acirc",0xE2},{"atilde",0xE3},{"auml",0xE4},{"aring",0xE5},
        {"aelig",0xE6},{"ccedil",0xE7},{"egrave",0xE8},{"eacute",0xE9},{"ecirc",0xEA},
        {"euml",0xEB},{"igrave",0xEC},{"iacute",0xED},{"icirc",0xEE},{"iuml",0xEF},
        {"eth",0xF0},{"ntilde",0xF1},{"ograve",0xF2},{"oacute",0xF3},{"ocirc",0xF4},
        {"otilde",0xF5},{"ouml",0xF6},{"divide",0xF7},{"oslash",0xF8},{"ugrave",0xF9},
        {"uacute",0xFA},{"ucirc",0xFB},{"uuml",0xFC},{"yacute",0xFD},{"thorn",0xFE},
        {"yuml",0xFF},{"OElig",0x152},{"oelig",0x153},{"Scaron",0x160},{"scaron",0x161},
        {"Yuml",0x178},{"fnof",0x192},{"circ",0x2C6},{"tilde",0x2DC},
        {"Alpha",0x391},{"Beta",0x392},{"Gamma",0x393},{"Delta",0x394},{"Epsilon",0x395},
        {"Zeta",0x396},{"Eta",0x397},{"Theta",0x398},{"Iota",0x399},{"Kappa",0x39A},
        {"Lambda",0x39B},{"Mu",0x39C},{"Nu",0x39D},{"Xi",0x39E},{"Omicron",0x39F},
        {"Pi",0x3A0},{"Rho",0x3A1},{"Sigma",0x3A3},{"Tau",0x3A4},{"Upsilon",0x3A5},
        {"Phi",0x3A6},{"Chi",0x3A7},{"Psi",0x3A8},{"Omega",0x3A9},
        {"alpha",0x3B1},{"beta",0x3B2},{"gamma",0x3B3},{"delta",0x3B4},{"epsilon",0x3B5},
        {"zeta",0x3B6},{"eta",0x3B7},{"theta",0x3B8},{"iota",0x3B9},{"kappa",0x3BA},
        {"lambda",0x3BB},{"mu",0x3BC},{"nu",0x3BD},{"xi",0x3BE},{"omicron",0x3BF},
        {"pi",0x3C0},{"rho",0x3C1},{"sigmaf",0x3C2},{"sigma",0x3C3},{"tau",0x3C4},
        {"upsilon",0x3C5},{"phi",0x3C6},{"chi",0x3C7},{"psi",0x3C8},{"omega",0x3C9},
        {"ensp",0x2002},{"emsp",0x2003},{"thinsp",0x2009},{"zwnj",0x200C},{"zwj",0x200D},
        {"lrm",0x200E},{"rlm",0x200F},{"ndash",0x2013},{"mdash",0x2014},{"horbar",0x2015},
        {"lsquo",0x2018},{"rsquo",0x2019},{"sbquo",0x201A},{"ldquo",0x201C},{"rdquo",0x201D},
        {"bdquo",0x201E},{"dagger",0x2020},{"Dagger",0x2021},{"bull",0x2022},
        {"hellip",0x2026},{"permil",0x2030},{"prime",0x2032},{"Prime",0x2033},
        {"lsaquo",0x2039},{"rsaquo",0x203A},{"oline",0x203E},{"frasl",0x2044},
        {"euro",0x20AC},{"trade",0x2122},{"larr",0x2190},{"uarr",0x2191},{"rarr",0x2192},
        {"darr",0x2193},{"harr",0x2194},{"lArr",0x21D0},{"rArr",0x21D2},{"hArr",0x21D4},
        {"forall",0x2200},{"part",0x2202},{"exist",0x2203},{"empty",0x2205},{"nabla",0x2207},
        {"isin",0x2208},{"notin",0x2209},{"ni",0x220B},{"prod",0x220F},{"sum",0x2211},
        {"minus",0x2212},{"lowast",0x2217},{"radic",0x221A},{"prop",0x221D},{"infin",0x221E},
        {"ang",0x2220},{"and",0x2227},{"or",0x2228},{"cap",0x2229},{"cup",0x222A},
        {"int",0x222B},{"there4",0x2234},{"sim",0x223C},{"cong",0x2245},{"asymp",0x2248},
        {"ne",0x2260},{"equiv",0x2261},{"le",0x2264},{"ge",0x2265},{"sub",0x2282},
        {"sup",0x2283},{"sube",0x2286},{"supe",0x2287},{"oplus",0x2295},{"otimes",0x2297},
        {"perp",0x22A5},{"sdot",0x22C5},{"loz",0x25CA},{"spades",0x2660},{"clubs",0x2663},
        {"hearts",0x2665},{"diams",0x2666},
        {"alefsym",0x2135},{"crarr",0x21B5},{"dArr",0x21D3},{"image",0x2111},{"lang",0x2329},
        {"lceil",0x2308},{"lfloor",0x230A},{"nsub",0x2284},{"piv",0x3D6},{"rang",0x232A},
        {"rceil",0x2309},{"real",0x211C},{"rfloor",0x230B},{"thetasym",0x3D1},{"uArr",0x21D1},
        {"upsih",0x3D2},{"weierp",0x2118},
    };
    for (size_t i = 0; i < text.size(); ++i) {
        if ((i & 4095) == 0 && currentJobCancelled()) return;
        char c = text[i];
        if (c == '&') {
            auto token = text.substr(i + 1, 14);
            auto end = token.find(';');
            auto name = token.substr(0, end);
            if (end != View::npos) {
                auto it = kEnts.find(name);
                if (it != kEnts.end()) {
                    out += "&#" + std::to_string(it->second) + ";";
                    i += end + 1;
                    continue;
                }
                if (name == "lt" || name == "gt" || name == "amp" || name == "quot" ||
                    name == "apos" || (name.size() > 1 && name[0] == '#' &&
                    name.find_first_not_of("0123456789xabcdefABCDEF", 1) == View::npos)) {
                    out.append(text.substr(i, end + 2));
                    i += end + 1;
                    continue;
                }
            }
            out += markup ? "&" : "&amp;";
        } else if (!markup && c == '<') out += "&lt;";
        else if (!markup && c == '>') out += "&gt;";
        else if (attribute && c == '"') out += "&quot;";
        else if (uint8_t(c) >= 32 || c == '\t' || c == '\r' || c == '\n') out += c;
    }
}

bool space(char c) { return std::isspace(uint8_t(c)); }
bool nameStart(char c) { return std::isalpha(uint8_t(c)) || c == '_'; }

std::string nameAt(View html, size_t& i) {
    std::string name;
    for (; i < html.size(); ++i) {
        char c = html[i];
        if (!nameStart(c) && !std::isdigit(uint8_t(c)) && c != ':' && c != '-' && c != '.') break;
        name += char(std::tolower(uint8_t(c)));
    }
    return name;
}

bool oneOf(View tag, std::initializer_list<View> tags) {
    return std::find(tags.begin(), tags.end(), tag) != tags.end();
}
}  // namespace

std::string expandHtmlEntities(const std::string& text) {
    if (text.find('&') == std::string::npos) return text;
    std::string result;
    escape(result, text, true);
    return result;
}

std::string normalizeHtmlToXhtml(const std::string& html) {
    std::string out;
    out.reserve(html.size());
    std::vector<std::string> stack;
    auto close = [&](std::initializer_list<View> targets, std::initializer_list<View> boundaries = {}) {
        for (size_t j = stack.size(); j > 0; --j) {
            if (oneOf(stack[j - 1], boundaries)) break;
            if (!oneOf(stack[j - 1], targets)) continue;
            while (stack.size() >= j) {
                out += "</" + stack.back() + ">";
                stack.pop_back();
            }
            break;
        }
    };
    const View view(html);
    for (size_t i = 0; i < html.size(); ) {
        if (currentJobCancelled()) return {};
        if (html[i] != '<') {
            size_t end = std::min(html.find('<', i), html.size());
            escape(out, view.substr(i, end-i), false);
            i = end;
            continue;
        }
        ++i;
        if (view.substr(i,8) == "![CDATA[") {
            size_t end = html.find("]]>", i+8);
            if (end == View::npos) {
                escape(out, view.substr(i+8), false);
                break;
            }
            out.append(html, i-1, end+4-i);
            i = end+3;
            continue;
        }
        if (i < html.size() && (html[i] == '!' || html[i] == '?')) {
            View delimiter = view.substr(i,3) == "!--" ? "-->" : ">";
            size_t end = html.find(delimiter, i);
            i = end == View::npos ? html.size() : end + delimiter.size();
            continue;
        }
        bool closing = i < html.size() && html[i] == '/';
        if (closing) ++i;
        if (i == html.size() || !nameStart(html[i])) {
            out += closing ? "&lt;/" : "&lt;";
            continue;
        }
        auto tag = nameAt(html, i);
        bool pageBreak = tag == "mbp:pagebreak";
        if (tag.rfind("mbp:", 0) == 0) tag = pageBreak ? "div" : "span";
        if (closing) {
            size_t end = html.find('>', i);
            i = end == View::npos ? html.size() : end + 1;
            if (!pageBreak) close({tag});
            continue;
        }
        if (oneOf(tag, {"p","div","ul","ol","li","dl","dt","dd","table","tr","td","th","blockquote",
                        "h1","h2","h3","h4","h5","h6","hr","section","pre","body"}))
            close({"p"}, {"table","ul","ol","dl"});
        if (tag == "li") close({"li"}, {"ul","ol"});
        if (tag == "dt" || tag == "dd") close({"dt","dd"}, {"dl"});
        if (tag == "tr") close({"tr"}, {"table"});
        if (tag == "th" || tag == "td") close({"th","td"}, {"tr","table"});
        if (tag == "body") close({"head"});
        if (tag == "a") close({"a"});
        if (stack.size() >= 256) close({stack.back()});
        out += "<" + tag;
        if (pageBreak) out += " class=\"pagebreak\"";
        bool empty = pageBreak || oneOf(tag, {"area","base","br","col","embed","hr","img","input","link",
                                            "meta","param","source","track","wbr"});
        while (i < html.size() && html[i] != '>') {
            if (currentJobCancelled()) return {};
            if (html[i] == '<') break;
            if (html[i] == '/' && view.substr(i,2) == "/>") empty = true;
            if (!nameStart(html[i])) { ++i; continue; }
            auto name = nameAt(html, i);
            while (i < html.size() && space(html[i])) ++i;
            View value;
            if (i < html.size() && html[i] == '=') {
                ++i;
                while (i < html.size() && space(html[i])) ++i;
                if (i < html.size() && (html[i] == '"' || html[i] == '\'')) {
                    const char quote = html[i++];
                    size_t end = html.find(quote, i);
                    if (end == View::npos) end = std::min(html.find('>', i), html.size());
                    value = view.substr(i,end-i);
                    i = end + (end < html.size() && html[end] == quote);
                } else {
                    size_t start = i;
                    while (i < html.size() && !space(html[i]) && html[i] != '>' &&
                           html[i] != '<' && view.substr(i,2) != "/>") ++i;
                    value = view.substr(start,i-start);
                }
            }
            if (name.rfind("mbp:",0) == 0 || (pageBreak && name == "class")) continue;
            out += " " + name + "=\"";
            escape(out, value, false, true);
            out += '"';
        }
        if (i < html.size() && html[i] == '>') ++i;
        out += empty ? "/>" : ">";
        if (!empty) stack.push_back(tag);
    }
    while (!stack.empty()) {
        out += "</" + stack.back() + ">";
        stack.pop_back();
    }
    return out;
}
}  // namespace docucraft
