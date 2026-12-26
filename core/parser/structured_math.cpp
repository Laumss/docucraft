#include "structured_math.h"
#include "util/cancel.h"

#include <pugixml.hpp>
#include <cstring>
#include <string_view>
#include <vector>

namespace docucraft {
namespace {
using Node = pugi::xml_node;
using std::string;

std::string_view tag(Node n) {
    auto* colon = std::strchr(n.name(), ':');
    return colon ? colon + 1 : n.name();
}

string expression(Node n, int depth) {
    if (!n || currentJobCancelled() || depth > 80) return {};
    const auto name = tag(n);
    if (name == "annotation" || name == "annotation-xml" ||
        (name.size() >= 2 && name.substr(name.size()-2) == "Pr")) return {};
    if (name == "semantics" || name == "math") {
        for (Node c : n.children()) {
            if (tag(c) != "annotation" ||
                std::string_view(c.child_value()).find_first_not_of(" \t\n\r") == string::npos) continue;
            const std::string_view encoding = c.attribute("encoding").value();
            if (encoding == "application/x-tex" || encoding == "application/tex" ||
                encoding == "application/x-latex" || encoding == "text/latex") return c.child_value();
        }
        if (name == "semantics") {
            for (Node c : n.children()) {
                auto part = expression(c, depth+1);
                if (!part.empty()) return part;
            }
            return {};
        }
    }
    if (name == "mspace") return " ";
    std::vector<string> args;
    for (Node c : n.children()) {
        if (currentJobCancelled()) return {};
        if (c.type() == pugi::node_element) {
            auto part = expression(c, depth+1);
            if (!part.empty()) args.push_back(std::move(part));
        } else if (c.type() == pugi::node_pcdata || c.type() == pugi::node_cdata) {
            string part = c.value();
            if (part.find_first_not_of(" \t\n\r") != string::npos) args.push_back(std::move(part));
        }
    }
    if (args.empty()) return {};
    if (args.size() >= 2) {
        if (name == "mfrac" || name == "f") return "\\frac{" + args[0] + "}{" + args[1] + "}";
        if (name == "mroot") return "√[" + args[1] + "](" + args[0] + ")";
        if (name == "rad") return "√[" + args[0] + "](" + args[1] + ")";
        if (name == "msup" || name == "sSup" || name == "mover")
            return args[0] + "^{" + args[1] + "}";
        if (name == "msub" || name == "sSub" || name == "munder")
            return args[0] + "_{" + args[1] + "}";
        if (args.size() >= 3 && (name == "msubsup" || name == "sSubSup" || name == "munderover"))
            return args[0] + "_{" + args[1] + "}^{" + args[2] + "}";
    }
    string text;
    for (const auto& arg : args) {
        if (!text.empty()) {
            if (name == "mtable" || name == "m") text += "; ";
            else if (name == "mtr" || name == "mr" || name == "mfenced") text += ", ";
        }
        text += arg;
    }
    if (name == "mfenced")
        return string(n.attribute("open").as_string("(")) + text + n.attribute("close").as_string(")");
    if (name == "msqrt" || name == "rad") return "\\sqrt{" + text + "}";
    if (name == "mtable" || name == "m") return "[" + text + "]";
    return text;
}
}  // namespace

std::string structuredMath(const pugi::xml_node& root) {
    // A spoken description must not replace a TeX annotation or a
    // presentation tree. Some producers supply only the alternate text.
    auto tex = expression(root, 0);
    if (tex.empty() && !currentJobCancelled()) tex = root.attribute("alttext").value();
    return tex;
}
}  // namespace docucraft
