#include "parser/md_parser.h"
#include "image/image_decoder.h"

#include <algorithm>
#include <cassert>
#include <string>

using namespace docucraft;

int main() {
    const std::string chart = R"(xychart-beta
    title "每月总量"
    x-axis ["一","二","三"]
    y-axis "数量" 0 --> 100
    bar [0,25,100]
)";
    auto parse = [](const std::string& source, std::string lang = "mermaid") {
        Document doc;
        assert(parseMarkdownFromString("```" + lang + "\n" + source + "\n```\n", &doc));
        assert(doc.blocks.size() == 1);
        return doc;
    };
    auto render = [&](const std::string& source) {
        const auto doc = parse(source);
        assert(doc.blocks[0].kind == BlockKind::Image && doc.blocks[0].imageIndex == 0);
        const auto& image = doc.images.at(0);
        assert(image.altText == "每月总量");
        Bitmap8 bitmap;
        assert(decodeToGray(image.rawBytes.data(), image.rawBytes.size(), &bitmap));
        assert(bitmap.width == image.width && bitmap.height == image.height);
        return bitmap;
    };
    const auto outline = render("%% docucraft: outline\n" + chart);
    const auto solid = render("%% docucraft: solid\n" + chart);
    const auto hatch = render("%% docucraft: hatch\n" + chart);
    assert(render(chart).pixels == hatch.pixels);
    auto scale = chart;
    scale.replace(chart.find("--> 100"), 7, "--> 700");
    const auto hundreds = render(scale);
    bool grid = false;
    for (int y = 277; y <= 281; ++y) {
        const auto row = hundreds.pixels.begin() + y * hundreds.width;
        if (std::count(row + 160, row + 1880, 136) > 500) grid = true;
    }
    assert(grid);
    auto ink = [](const Bitmap8& bm) {
        return std::count_if(bm.pixels.begin(), bm.pixels.end(), [](auto v) { return v < 128; });
    };
    assert(ink(outline) < ink(hatch) && ink(hatch) < ink(solid));
    auto height = [&](int x) {
        int n = 0;
        for (int y = solid.height / 5; y < solid.height * 9 / 10; ++y)
            n += solid.pixels[y * solid.width + x] < 128;
        return n;
    };
    assert(height(solid.width / 4) < 20);
    assert(height(solid.width / 2) > solid.height / 8);
    assert(height(solid.width * 5 / 6) > 3 * height(solid.width / 2));
    const std::string flow = R"(flowchart TD
A["选择文件"] --> B["核对页面"]
B --> C["排版"]
C --> D["预览"]
D --> E["确认图表与正文位置"]
E --> F["检查结果"]
)";
    const auto chain = parse(flow);
    const auto cycle = parse(flow + "F --> B");
    assert(chain.images.size() == 1 && cycle.images.size() == 1);
    auto flowPixels = [](const ImageData& image) {
        Bitmap8 bm;
        assert(decodeToGray(image.rawBytes.data(), image.rawBytes.size(), &bm));
        return bm;
    };
    const std::string branch = "flowchart TD\nA --> B[检查]\nA --> C[导出]\nB --> D\nC --> D";
    const auto compact = parse(branch);
    const auto wrapped = parse("flowchart TD\nA --> B[检查文档的章节标题、页边距和插图位置]\n"
                               "A --> C[导出]\nB --> D\nC --> D");
    assert(compact.images.size() == 1 && wrapped.images.size() == 1);
    assert(wrapped.images[0].height > compact.images[0].height);
    assert(parse("flowchart TD\nA[检查🫠] --> B").images.empty());
    auto dense = chart.substr(0, chart.find("x-axis"));
    dense += "x-axis [一月份,二月份,三月份,四月份,五月份,六月份,七月份,八月份,九月份,十月份,十一月份,十二月份]\n"
             "bar [123456,123456,123456,123456,123456,123456,123456,123456,123456,123456,123456,123456]";
    assert(parse(dense).images.size() == 1);
    const auto straight = flowPixels(chain.images.front());
    const auto loop = flowPixels(cycle.images.front());
    assert(straight.height == loop.height && ink(loop) > ink(straight));
    int longest = 0;
    for (int x = loop.width * 9 / 10; x < loop.width; ++x) {
        int length = 0;
        for (int y = 0; y < loop.height; ++y) {
            length = loop.pixels[y * loop.width + x] < 128 ? length + 1 : 0;
            longest = std::max(longest, length);
        }
    }
    assert(longest > loop.height * 6 / 10 && longest < loop.height * 8 / 10);
    assert(parse("graph TB\nA[Start] --> B --> C").images.size() == 1);
    assert(parse("flowchart TD\nA --> B\nA --> C\nB --> D\nC --> D").images.size() == 1);
    assert(parse("flowchart TD\nA --> B\nstyle A fill:red").images.empty());
    for (const auto& source : {std::string("flowchart TD\nA -->"), chart + "line [1,2,3]",
            chart.substr(0, chart.find("bar")) + "bar [1,2]",
            chart.substr(0, chart.find("bar")) + "bar [1,2,101]",
            chart.substr(0, chart.find("bar")) + "bar [1,nan,3]"}) {
        const auto doc = parse(source);
        assert(doc.images.empty() && doc.blocks.front().kind == BlockKind::CodeBlock);
        assert(!doc.blocks.front().runs.empty());
    }
    assert(parse(chart, "text").blocks[0].kind == BlockKind::CodeBlock);
}
