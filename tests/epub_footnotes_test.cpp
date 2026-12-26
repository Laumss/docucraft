// parser/epub_footnotes.cpp: note placement, numbering, target matching, and
// that the serialized path leaves everything else as written.
// g++ -std=c++17 -I core -I third_party/pugixml/src
//     tests/epub_footnotes_test.cpp core/parser/epub_footnotes.cpp
//     third_party/pugixml/src/pugixml.cpp -o /tmp/t && /tmp/t
#include "parser/epub_footnotes.h"

#include <cstdio>
#include <regex>
#include <string>

using namespace docucraft;

namespace {

int g_failures = 0;

void expect(bool ok, const char* what, const std::string& detail = {}) {
    if (ok) return;
    ++g_failures;
    std::printf("FAIL %s\n%s\n", what, detail.c_str());
}

std::string page(const std::string& body) {
    return "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<!DOCTYPE html>\n"
           "<html xmlns:epub=\"http://www.idpf.org/2007/ops\"><head><title>t</title></head><body>"
           + body + "</body></html>";
}

std::string aside(const std::string& id, const std::string& text) {
    const std::string attr = id.empty() ? "" : " id=\"" + id + "\"";
    return "<aside epub:type=\"footnote\"" + attr + "><ol class=\"c\"><li class=\"i\">" + text
           + "</li></ol></aside>";
}

std::string iconRef(const std::string& id, const std::string& alt) {
    return "<sup class=\"s\"><a epub:type=\"noteref\" href=\"#" + id
           + "\"> <img src=\"https://x/i.png\" alt=\"" + alt + "\"/></a></sup>";
}

std::string run(const std::string& xhtml, EpubFootnoteStats* stats, bool* changed = nullptr) {
    std::string out;
    const bool ok = rewriteEpubFootnotes(xhtml.data(), xhtml.size(), &out, stats);
    if (changed) *changed = ok;
    return ok ? out : xhtml;
}

// Tags and attributes stripped: the order a reader meets the text in.
std::string text(const std::string& xhtml) {
    const size_t start = xhtml.find("<body>") + 6;
    const size_t end = xhtml.find("</body>");
    return std::regex_replace(xhtml.substr(start, end - start), std::regex("<[^>]*>"), "|");
}

std::string squeeze(std::string s) {
    return std::regex_replace(s, std::regex("\\|+"), "|");
}

void movesNoteAfterItsParagraph() {
    EpubFootnoteStats stats;
    const std::string out = run(page("<p>before</p>" + aside("n1", "note one")
                                     + "<p>cited" + iconRef("n1", "note one") + "tail</p><p>after</p>"),
                                &stats);
    expect(squeeze(text(out)) == "|before|cited|[1]|tail|[1] note one|after|", "note follows paragraph",
           squeeze(text(out)));
    expect(stats.moved == 1 && stats.unresolved == 0 && stats.orphans == 0, "stats");
    expect(out.find("<img") == std::string::npos, "icon removed");
    expect(out.find("noteref") == std::string::npos, "no link left");
    expect(out.find("<aside") == std::string::npos, "aside gone");
    expect(out.find("id=\"n1\"") != std::string::npos, "note keeps its id");
    expect(out.find("class=\"hc-note\"") != std::string::npos, "note box");
    expect(out.find("<sup class=\"s\"><span>[1]</span></sup>") != std::string::npos,
           "existing sup kept", out);
}

void numbersInOrderOfReference() {
    EpubFootnoteStats stats;
    const std::string out = run(page(aside("a", "A") + aside("b", "B") + "<p>x" + iconRef("b", "B")
                                     + "y" + iconRef("a", "A") + "</p>"),
                                &stats);
    expect(squeeze(text(out)) == "|x|[1]|y|[2]|[1] B|[2] A|", "two notes of one paragraph",
           squeeze(text(out)));
}

// Seen in the wild: the aside has no id and the link repeats another note's id.
void pictureCopyBeatsWrongTarget() {
    EpubFootnoteStats stats;
    const std::string out = run(page("<p>one" + iconRef("n1", "note one") + "</p>" + aside("n1", "note one")
                                     + aside("", "note two") + "<p>two" + iconRef("n1", "note two") + "</p>"),
                                &stats);
    expect(squeeze(text(out)) == "|one|[1]|[1] note one|two|[2]|[2] note two|", "wrong id, right alt",
           squeeze(text(out)));
    expect(stats.moved == 2 && stats.orphans == 0, "both moved");
}

void strayReferenceJoinsPreviousParagraph() {
    EpubFootnoteStats stats;
    const std::string out = run(page("<p>heading</p>\n" + aside("n1", "note") + "\n" + iconRef("n1", "note")
                                     + "\n" + aside("n2", "other") + "<p>body" + iconRef("n2", "other") + "</p>"),
                                &stats);
    expect(squeeze(text(out)).find("|heading|[1]|[1] note|") == 0, "stray sup joins the paragraph",
           squeeze(text(out)));
}

void textReferenceKeepsItsMark() {
    EpubFootnoteStats stats;
    const std::string out = run(page("<p>x<a epub:type=\"noteref\" href=\"#n\" class=\"k\">3</a></p>"
                                     "<aside epub:type=\"footnote\" id=\"n\"><p class=\"q\">3. own number</p></aside>"
                                     "<p>y<sup><a epub:type=\"noteref\" href=\"#m\">4</a></sup></p>"
                                     "<aside epub:type=\"footnote\" id=\"m\"><p>no number</p></aside>"),
                                &stats);
    expect(squeeze(text(out)) == "|x|3|3. own number|y|4|4 no number|", "text marks", squeeze(text(out)));
    expect(out.find("<sup>3</sup>") != std::string::npos, "bare link becomes sup", out);
    expect(out.find("class=\"q\"") == std::string::npos, "book class dropped from the note", out);
}

void secondReferenceSharesTheNote() {
    EpubFootnoteStats stats;
    const std::string out = run(page(aside("n", "note") + "<p>x" + iconRef("n", "note") + "</p><p>y"
                                     + iconRef("n", "note") + "</p>"),
                                &stats);
    expect(squeeze(text(out)) == "|x|[1]|[1] note|y|[1]|", "one note, two references", squeeze(text(out)));
    expect(stats.moved == 1, "moved once");
}

void placementInListsAndTables() {
    EpubFootnoteStats stats;
    const std::string out = run(page(aside("a", "A") + aside("b", "B")
                                     + "<ul><li>item" + iconRef("a", "A") + "</li><li>next</li></ul>"
                                     + "<table><tr><td>cell" + iconRef("b", "B") + "</td></tr></table><p>after</p>"),
                                &stats);
    expect(out.find("</blockquote></li><li>next") != std::string::npos, "stays in its list item", out);
    expect(out.find("</table><blockquote") != std::string::npos, "goes below the table", out);
}

void listShapedNoteIsMoved() {
    EpubFootnoteStats stats;
    const std::string out = run(page("<p>x<a epub:type=\"noteref\" href=\"#n\">1</a></p><ol>"
                                     "<li epub:type=\"footnote\" id=\"n\">note</li></ol><p>y</p>"),
                                &stats);
    expect(squeeze(text(out)) == "|x|1|1 note|y|", "li note", squeeze(text(out)));
    expect(out.find("<ol") == std::string::npos, "empty list removed", out);
}

void noteWithItsOwnReferenceStaysPut() {
    EpubFootnoteStats stats;
    bool changed = true;
    run(page("<aside epub:type=\"footnote\" id=\"n\"><p>x<a epub:type=\"noteref\" href=\"#n\">1</a></p></aside>"),
        &stats, &changed);
    expect(!changed && stats.unresolved == 1, "self reference left alone");
}

void leavesFileAloneWithoutTarget() {
    EpubFootnoteStats stats;
    bool changed = true;
    const std::string source = page("<p>x<a epub:type=\"noteref\" href=\"notes.xhtml#n\"><img src=\"i.png\" alt=\"note\"/></a></p>"
                                    + aside("o", "orphan"));
    run(source, &stats, &changed);
    expect(!changed, "nothing moved");
    expect(stats.unresolved == 1 && stats.orphans == 1, "stats counted");
}

void keepsEverythingElseAsWritten() {
    EpubFootnoteStats stats;
    const std::string rest = "<p class='a' title='say \"hi\"'>A&nbsp;B &amp; C&#160;<i>d</i> <b>e</b></p>"
                             "<!-- comment --><pre>  keep\n  this </pre>";
    const std::string out = run(page(rest + aside("n", "n &amp; &quot;m&quot;") + "<p>x"
                                     + iconRef("n", "n &amp; &quot;m&quot;") + "</p>"),
                                &stats);
    expect(out.rfind("<?xml version=\"1.0\" encoding=\"utf-8\"?><!DOCTYPE html><html", 0) == 0,
           "declaration and doctype", out);
    expect(out.find("A&nbsp;B &amp; C&#160;<i>d</i> <b>e</b>") != std::string::npos, "entities, spaces", out);
    expect(out.find("<!-- comment --><pre>  keep\n  this </pre>") != std::string::npos, "comment, pre", out);
    expect(out.find("title=\"say &quot;hi&quot;\"") != std::string::npos, "attribute quotes", out);
    expect(out.find("n &amp; &quot;m&quot;") != std::string::npos, "note text raw", out);
    expect(stats.moved == 1 && stats.orphans == 0, "matched through escaping");

    EpubFootnoteStats reparsed;
    std::string again;
    expect(!rewriteEpubFootnotes(out.data(), out.size(), &again, &reparsed), "second pass finds nothing");
}

void rejectsBrokenXml() {
    EpubFootnoteStats stats;
    const std::string broken = "<html><body><p>x<a epub:type=\"noteref\" href=\"#n\">1</p></body>";
    std::string out;
    expect(!rewriteEpubFootnotes(broken.data(), broken.size(), &out, &stats), "broken file left alone");
}

}  // namespace

int main() {
    movesNoteAfterItsParagraph();
    numbersInOrderOfReference();
    pictureCopyBeatsWrongTarget();
    strayReferenceJoinsPreviousParagraph();
    textReferenceKeepsItsMark();
    secondReferenceSharesTheNote();
    placementInListsAndTables();
    listShapedNoteIsMoved();
    noteWithItsOwnReferenceStaysPut();
    leavesFileAloneWithoutTarget();
    keepsEverythingElseAsWritten();
    rejectsBrokenXml();
    if (g_failures == 0) std::printf("ok\n");
    return g_failures == 0 ? 0 : 1;
}
