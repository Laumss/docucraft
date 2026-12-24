#include "parser/html_normalizer.h"

#include <cassert>
#include <string>
#include <pugixml.hpp>

int main() {
    std::string text = docucraft::normalizeHtmlToXhtml(
        "<HTML><body><P><font size=4>fish & chips &mdash; &euro; &alpha; &nbsp;</font>"
        "<p><img recindex=00001 alt='A & B'><br>2 < 3<mbp:pagebreak/>"
        "<ul><li>A<li>B</ul><dl><dt>C<dd>D<dt>E<dd>F</dl>"
        "<table><tr><td>X<td>Y<tr><td>Z</table></body></HTML>");
    pugi::xml_document xml;
    assert(xml.load_string(text.c_str()));
    assert(xml.select_nodes("//body/p").size() == 2);
    auto font = xml.select_node("//font").node();
    assert(font.attribute("size").as_int() == 4);
    assert(std::string(font.child_value()) == "fish & chips — € α \xc2\xa0");
    auto image = xml.select_node("//img").node();
    assert(std::string(image.attribute("recindex").value()) == "00001");
    assert(std::string(image.attribute("alt").value()) == "A & B");
    assert(text.find("mbp:") == std::string::npos);
    assert(xml.select_nodes("//ul/li").size() == 2);
    assert(xml.select_nodes("//dl/dt").size() == 2);
    assert(xml.select_nodes("//dl/dd").size() == 2);
    assert(xml.select_nodes("//table/tr").size() == 2);
    assert(xml.select_nodes("//tr/td").size() == 3);
    text = docucraft::normalizeHtmlToXhtml(
        "<body><p><![CDATA[Leaf & stem]]><p class=sample>Rock &roll &unknown;</body>");
    assert(xml.load_string(text.c_str()));
    assert(std::string(xml.select_node("//p").node().child_value()) == "Leaf & stem");
    assert(std::string(xml.select_node("//p[@class='sample']").node().child_value()) == "Rock &roll &unknown;");
}
