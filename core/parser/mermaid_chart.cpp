#include "mermaid_chart.h"

#include <algorithm>
#include <cctype>
#include <cmath>
#include <climits>
#include <iomanip>
#include <locale>
#include <memory>
#include <sstream>
#include <type_traits>

#include <mupdf/fitz.h>

#include "layout/line_break_rules.h"
#include "render/page_raster.h"
#include "util/cancel.h"

namespace docucraft {
namespace {

enum class Fill { Outline, Solid, Hatch };

struct Chart {
    std::string title, unit;
    std::vector<std::string> labels;
    std::vector<double> values;
    double maximum = 0;
    Fill fill = Fill::Hatch;
};

template<class T>
bool readList(std::istream& in, std::vector<T>& items) {
    char c;
    if (!items.empty() || !(in >> c) || c != '[') return false;
    do {
        if (items.size() >= 24) return false;
        T item;
        if constexpr (std::is_same_v<T, std::string>) {
            in >> std::ws;
            if (in.peek() == '"') {
                if (!(in >> std::quoted(item))) return false;
            } else {
                while (in && in.peek() != ',' && in.peek() != ']' && in.peek() != EOF)
                    item += (char)in.get();
                item.erase(item.find_last_not_of(" \t") + 1);
            }
            if (item.empty() || item.size() > 64) return false;
        } else if (!(in >> item) || !std::isfinite(item) || item < 0) return false;
        items.push_back(std::move(item));
    } while (in >> c && c == ',');
    return in && c == ']';
}

bool parseChart(const std::string& source, Chart& chart) {
    std::istringstream lines(source);
    std::string line, key;
    bool header = false;
    while (std::getline(lines, line)) {
        std::istringstream in(line);
        in.imbue(std::locale::classic());
        if (!(in >> key)) continue;
        if (key.compare(0, 2, "%%") == 0) {
            std::string tag, style;
            if (key == "%%" && in >> tag >> style && tag == "docucraft:") {
                if (style == "solid") chart.fill = Fill::Solid;
                if (style == "hatch") chart.fill = Fill::Hatch;
                if (style == "outline") chart.fill = Fill::Outline;
            }
            continue;
        }
        if (!header) {
            if (key != "xychart-beta" && key != "xychart") return false;
            header = true;
        } else if (key == "title" && chart.title.empty()) {
            if (!(in >> std::quoted(chart.title)) || chart.title.size() > 160) return false;
        } else if (key == "x-axis") {
            if (!readList(in, chart.labels)) return false;
        } else if (key == "y-axis" && chart.maximum == 0) {
            in >> std::ws;
            if (in.peek() == '"' && (!(in >> std::quoted(chart.unit)) || chart.unit.size() > 64))
                return false;
            double minimum;
            std::string arrow;
            if (!(in >> minimum >> arrow >> chart.maximum) || minimum != 0 || arrow != "-->" ||
                !std::isfinite(chart.maximum) || chart.maximum <= 0) return false;
        } else if (key == "bar") {
            if (!readList(in, chart.values)) return false;
        } else return false;
        if (!(in >> std::ws).eof()) return false;
    }
    if (chart.values.empty() || chart.labels.size() != chart.values.size()) return false;
    const double peak = *std::max_element(chart.values.begin(), chart.values.end());
    if (!chart.maximum) chart.maximum = std::max(1.0, peak);
    return peak <= chart.maximum;
}

std::string number(double v) {
    std::ostringstream out;
    out.imbue(std::locale::classic());
    out << std::setprecision(10) << v;
    return out.str();
}

struct Caption {
    FooterStrip strip;
    int descent = 0;

    bool measure(const std::string& text, int size, FontFace& latin, FontFace& cjk, bool bold = false) {
        strip = renderFooterStrip(text, size, bold, &latin, &cjk);
        const auto count = std::count_if(text.begin(), text.end(), [](unsigned char c) {
            return (c & 0xc0) != 0x80;
        });
        if (strip.glyphs.size() != (size_t)count || strip.inkRight <= strip.inkLeft) return false;
        descent = 0;
        for (const auto& g : strip.glyphs) descent = std::max(descent, g.height - g.bearingTop);
        return true;
    }

    int width() const { return strip.inkRight - strip.inkLeft; }

    void draw(Bitmap8& bm, int center, int cy) const {
        int x = center - (strip.inkLeft + strip.inkRight) / 2;
        const int baseline = cy + (strip.capHeight - descent) / 2;
        for (const auto& g : strip.glyphs) {
            for (int row = 0; row < g.height; ++row) {
                const int y = baseline - g.bearingTop + row;
                if (y < 0 || y >= bm.height) continue;
                for (int col = 0; col < g.width; ++col) {
                    const int dx = x + g.bearingLeft + col;
                    if (dx < 0 || dx >= bm.width) continue;
                    auto& dst = bm.pixels[y * bm.width + dx];
                    dst = std::min(dst, (uint8_t)(255 - g.pixels[row * g.width + col]));
                }
            }
            x += g.advance;
        }
    }
};

bool wrapLabel(const std::string& text, int limit, int size, int maxLines,
               FontFace& latin, FontFace& cjk, std::vector<Caption>& lines) {
    lines.clear();
    Caption full;
    if (!full.measure(text, size, latin, cjk)) return false;
    if (full.width() <= limit) {
        lines.push_back(std::move(full));
        return true;
    }
    const int n = (int)full.strip.glyphs.size();
    std::vector<int> offset(n + 1), cp(n), width(n + 1);
    for (int i = 0; i < n; ++i) {
        offset[i + 1] = offset[i] + fz_chartorune(&cp[i], text.c_str() + offset[i]);
        if (offset[i + 1] > (int)text.size() || cp[i] == 0xfffd) return false;
        width[i + 1] = width[i] + full.strip.glyphs[i].advance;
    }
    auto word = [](int c) { return c < 128 && std::isalnum(c); };
    for (int i = 0; i < n;) {
        if ((int)lines.size() >= maxLines) return false;
        const int remaining = width[n] - width[i];
        const int count = std::max(1, (remaining + limit - 1) / limit);
        int end = -1, best = INT_MAX;
        for (int j = i + 1; j <= n && width[j] - width[i] <= limit; ++j) {
            if (j < n && (linebreak::isLineStartForbidden(cp[j]) ||
                          linebreak::isLineEndForbidden(cp[j - 1]))) continue;
            const int penalty = j < n && word(cp[j - 1]) && word(cp[j]) ? limit : 0;
            const int cost = std::abs(width[j] - width[i] - remaining / count) + penalty;
            if (cost <= best) { best = cost; end = j; }
        }
        if (end < 0) return false;
        auto& line = lines.emplace_back();
        if (!line.measure(text.substr(offset[i], offset[end] - offset[i]), size, latin, cjk) ||
            line.width() > limit) return false;
        i = end;
        while (i < n && cp[i] == ' ') ++i;
    }
    return true;
}

void rect(Bitmap8& bm, int x0, int y0, int x1, int y1, uint8_t color = 0) {
    x0 = std::max(0, x0);
    x1 = std::min(bm.width, x1);
    if (x1 <= x0) return;
    for (int y = std::max(0, y0); y < std::min(bm.height, y1); ++y)
        std::fill_n(&bm.pixels[y * bm.width + x0], x1 - x0, color);
}

void hatch(Bitmap8& bm, int x0, int y0, int x1, int y1) {
    for (int y = y0; y < y1; ++y)
        for (int x = x0; x < x1; ++x)
            if ((x + y) % 28 < 5) bm.pixels[y * bm.width + x] = 0;
}

struct Flow {
    struct Node {
        std::string id, text;
        int rank = 0;
        int x = 0;
    };
    struct Edge {
        int from, to;
        bool back = false;
    };
    std::vector<Node> nodes;
    std::vector<Edge> edges;
};

bool parseFlow(const std::string& source, Flow& flow) {
    std::istringstream lines(source);
    std::string line;
    bool header = false;
    while (std::getline(lines, line)) {
        std::istringstream in(line);
        in >> std::ws;
        if (in.eof() || line.compare((size_t)in.tellg(), 2, "%%") == 0) continue;
        if (!header) {
            std::string kind, dir, extra;
            if (!(in >> kind >> dir) || (kind != "flowchart" && kind != "graph") ||
                (dir != "TD" && dir != "TB") || in >> extra) return false;
            header = true;
            continue;
        }
        auto readNode = [&]() -> int {
            std::string id, text;
            in >> std::ws;
            while (std::isalnum(in.peek()) || in.peek() == '_') id += (char)in.get();
            if (id.empty() || id.size() > 64 || id == "end") return -1;
            in >> std::ws;
            if (in.peek() == '[') {
                in.get();
                in >> std::ws;
                if (in.peek() == '"') {
                    char end;
                    if (!(in >> std::quoted(text) >> end) || end != ']') return -1;
                } else if (!std::getline(in, text, ']') || in.eof()) return -1;
                if (text.empty() || text.size() > 192 || text.find_first_of("<>[]") != std::string::npos)
                    return -1;
            }
            for (int i = 0; i < (int)flow.nodes.size(); ++i) {
                if (flow.nodes[i].id != id) continue;
                if (!text.empty()) flow.nodes[i].text = text;
                return i;
            }
            if (flow.nodes.size() >= 18) return -1;
            flow.nodes.push_back({id, text.empty() ? id : text});
            return (int)flow.nodes.size() - 1;
        };
        int from = readNode();
        if (from < 0) return false;
        while (!(in >> std::ws).eof()) {
            if (in.get() != '-' || in.get() != '-' || in.get() != '>') return false;
            const int to = readNode();
            if (to < 0 || from == to || flow.edges.size() >= 24) return false;
            flow.edges.push_back({from, to});
            from = to;
        }
    }
    return !flow.edges.empty();
}

bool drawFlow(Flow& flow, FontFace& latin, FontFace& cjk, Bitmap8& bm) {
    auto& nodes = flow.nodes;
    std::vector<int> state(nodes.size()), order;
    auto visit = [&](auto&& self, int i) -> void {
        state[i] = 1;
        for (auto& edge : flow.edges) {
            if (edge.from != i) continue;
            if (state[edge.to] == 1) edge.back = true;
            else if (!state[edge.to]) self(self, edge.to);
        }
        order.push_back(i);
        state[i] = 2;
    };
    for (int i = 0; i < (int)nodes.size(); ++i)
        if (!state[i]) visit(visit, i);
    int levels = 1;
    for (auto it = order.rbegin(); it != order.rend(); ++it) {
        for (const auto& edge : flow.edges) {
            if (edge.from != *it || edge.back) continue;
            int& rank = nodes[edge.to].rank;
            rank = std::max(rank, nodes[*it].rank + 1);
            levels = std::max(levels, rank + 1);
        }
    }
    std::vector<int> counts(levels), seen(levels);
    for (const auto& node : nodes) ++counts[node.rank];
    const int cols = *std::max_element(counts.begin(), counts.end());
    if (cols > 3) return false;
    const bool loop = std::any_of(flow.edges.begin(), flow.edges.end(), [](auto& e) { return e.back; });
    constexpr int pad = 32, gap = 94, border = 5;
    const int step = (loop ? 1668 : 1824) / cols;
    const int halfW = cols == 1 ? 756 : step / 2 - 34;
    const int axis = loop ? 868 : 960;
    std::vector<std::vector<Caption>> labels(nodes.size());
    int size = cols == 1 ? 70 : 60;
    for (; size >= 44; size -= 4) {
        size_t i = 0;
        for (; i < nodes.size(); ++i)
            if (!wrapLabel(nodes[i].text, 2 * halfW - 132, size, 4, latin, cjk, labels[i])) break;
        if (i == nodes.size()) break;
    }
    if (size < 44) return false;
    const int lineH = size * 5 / 4;
    std::vector<int> halfH(levels), center(levels);
    for (size_t i = 0; i < nodes.size(); ++i) {
        const int rank = nodes[i].rank;
        halfH[rank] = std::max(halfH[rank], 30 + (int)labels[i].size() * lineH / 2);
    }
    int y = pad;
    for (int r = 0; r < levels; ++r) {
        center[r] = y + halfH[r];
        y += 2 * halfH[r] + gap;
    }
    bm.width = 1920;
    bm.height = y - gap + pad;
    if (bm.height > 6144) return false;
    bm.pixels.assign(bm.width * bm.height, 255);
    for (size_t i = 0; i < nodes.size(); ++i) {
        auto& node = nodes[i];
        const int r = node.rank;
        const int x = node.x = axis + (2 * seen[r]++ + 1 - counts[r]) * step / 2;
        const int l = x - halfW, t = center[r] - halfH[r], b = center[r] + halfH[r];
        rect(bm, l, t, x + halfW, b);
        rect(bm, l + border, t + border, x + halfW - border, b - border, 255);
        hatch(bm, l + border, t + border, l + 42, b - border);
        rect(bm, l + 42, t, l + 46, b);
        int cy = center[r] - ((int)labels[i].size() - 1) * lineH / 2;
        for (const auto& line : labels[i]) {
            line.draw(bm, x + 21, cy);
            cy += lineH;
        }
    }
    int returns = 0;
    for (const auto& edge : flow.edges) {
        const auto& a = nodes[edge.from];
        const auto& b = nodes[edge.to];
        const int y0 = center[a.rank], y1 = center[b.rank];
        if (edge.back) {
            if (++returns > 1 || counts[a.rank] != 1 || counts[b.rank] != 1) return false;
            const int rail = bm.width - 112;
            rect(bm, a.x + halfW, y0 - 4, rail + 4, y0 + 4);
            rect(bm, rail - 4, y1 - 4, rail + 4, y0 + 4);
            rect(bm, b.x + halfW, y1 - 4, rail, y1 + 4);
            for (int d = 0; d < 38; ++d)
                rect(bm, b.x + halfW + d, y1 - d / 2, b.x + halfW + d + 1, y1 + d / 2 + 1);
        } else {
            if (b.rank != a.rank + 1 || (counts[a.rank] > 1 && counts[b.rank] > 1 && a.x != b.x))
                return false;
            const int mid = y0 + halfH[a.rank] + gap / 2;
            rect(bm, a.x - 4, y0 + halfH[a.rank], a.x + 4, mid + 4);
            rect(bm, std::min(a.x, b.x) - 4, mid - 4, std::max(a.x, b.x) + 4, mid + 4);
            rect(bm, b.x - 4, mid, b.x + 4, y1 - halfH[b.rank] - 8);
            for (int d = 0; d < 38; ++d)
                rect(bm, b.x - d / 2, y1 - halfH[b.rank] - d, b.x + d / 2 + 1, y1 - halfH[b.rank] - d + 1);
        }
    }
    return true;
}

bool drawChart(const Chart& chart, FontFace& latin, FontFace& cjk, Bitmap8& bm) {
    constexpr int top = 184, bottom = 848, right = 1880;
    int ticks = 4;
    for (int n : {4, 5, 6, 7, 8}) {
        const double step = chart.maximum / n;
        if (step == 0) break;
        const double unit = step / std::pow(10.0, std::floor(std::log10(step)));
        if (std::abs(unit - 1) < 1e-8 || std::abs(unit - 2) < 1e-8 || std::abs(unit - 5) < 1e-8) {
            ticks = n;
            break;
        }
    }
    std::vector<Caption> scale(ticks + 1);
    int left = 128;
    for (int i = 0; i <= ticks; ++i) {
        if (!scale[i].measure(number(chart.maximum * (double(i) / ticks)), 39, latin, cjk)) return false;
        left = std::max(left, scale[i].width() + 62);
    }
    const int n = (int)chart.values.size();
    const double slot = double(right - left) / n;
    if (slot < 55) return false;
    const int half = std::min(130, int(slot * .285));
    std::vector<Caption> values(n);
    std::vector<std::vector<Caption>> labels(n);
    int labelH = 0;
    auto fit = [&](bool numeric) {
        for (int size = 46; size >= 30; size -= 2) {
            int i = 0;
            for (; i < n; ++i) {
                if (numeric) {
                    if (!values[i].measure(number(chart.values[i]), size, latin, cjk, true) ||
                        values[i].width() > slot - 12) break;
                } else if (!wrapLabel(chart.labels[i], (int)slot - 12, size, 2, latin, cjk, labels[i])) break;
            }
            if (i == n) return size;
        }
        return 0;
    };
    const int valueSize = fit(true), labelSize = fit(false);
    if (!valueSize || !labelSize) return false;
    for (const auto& lines : labels) labelH = std::max(labelH, (int)lines.size() * (labelSize + 10));
    bm.width = 1920;
    bm.height = bottom + 54 + labelH;
    bm.pixels.assign(bm.width * bm.height, 255);
    Caption title, unit;
    if (!chart.unit.empty()) {
        if (!unit.measure(chart.unit, 40, latin, cjk) || unit.width() > 620) return false;
        unit.draw(bm, right - unit.width() / 2, 65);
        const int key = right - unit.width() - 82;
        rect(bm, key, 46, key + 60, 84);
        rect(bm, key + 4, 50, key + 56, 80, 255);
        if (chart.fill == Fill::Hatch) hatch(bm, key + 4, 50, key + 56, 80);
        else rect(bm, key, 46, key + 60, chart.fill == Fill::Solid ? 84 : 57);
    }
    if (!chart.title.empty()) {
        int size = 62;
        do {
            if (!title.measure(chart.title, size, latin, cjk, true)) return false;
            size -= 2;
        } while (size >= 34 && title.width() > right - unit.width() - 210);
        if (title.width() > right - unit.width() - 210) return false;
        title.draw(bm, 40 + title.width() / 2, 62);
    }
    for (int i = 0; i <= ticks; ++i) {
        const int y = bottom - (bottom - top) * i / ticks;
        scale[i].draw(bm, left - 28 - scale[i].width() / 2, y);
        if (!i) rect(bm, left, y, right, y + 5);
        else for (int x = left; x < right; x += 32)
            rect(bm, x, y, std::min(x + 16, right), y + 3, 136);
    }
    for (int i = 0; i < n; ++i) {
        const int x = left + (int)std::lround((i + .5) * slot);
        const double value = chart.values[i];
        const int h = value == 0 ? 0 : std::max(1, (int)std::lround(value / chart.maximum * (bottom - top)));
        const int y = bottom - h;
        int cy = bottom + 30 + labelSize / 2;
        for (const auto& line : labels[i]) {
            line.draw(bm, x, cy);
            cy += labelSize + 10;
        }
        const int radius = values[i].width() / 2 + 6;
        rect(bm, x - radius, y - valueSize - 21, x + radius, y - 5, 255);
        values[i].draw(bm, x, y - valueSize / 2 - 13);
        rect(bm, x - half, y, x + half, bottom);
        if (chart.fill != Fill::Solid) {
            const int innerTop = y + (chart.fill == Fill::Outline ? 14 : 5);
            rect(bm, x - half + 5, innerTop, x + half - 5, bottom, 255);
            if (chart.fill == Fill::Hatch) hatch(bm, x - half + 5, innerTop, x + half - 5, bottom);
        }
    }
    return true;
}

bool encodePng(fz_context* ctx, Bitmap8& bm, ImageData* image) {
    fz_pixmap* pix = nullptr;
    fz_buffer* buffer = nullptr;
    fz_var(pix);
    fz_var(buffer);
    fz_try(ctx) {
        pix = fz_new_pixmap_with_data(ctx, fz_device_gray(ctx), bm.width, bm.height,
                                      nullptr, 0, bm.width, bm.pixels.data());
        buffer = fz_new_buffer_from_pixmap_as_png(ctx, pix, fz_default_color_params);
    }
    fz_always(ctx) { fz_drop_pixmap(ctx, pix); }
    fz_catch(ctx) { return false; }
    auto drop = [ctx](fz_buffer* b) { fz_drop_buffer(ctx, b); };
    std::unique_ptr<fz_buffer, decltype(drop)> owner(buffer, drop);
    unsigned char* data = nullptr;
    const size_t size = fz_buffer_storage(ctx, buffer, &data);
    if (!size) return false;
    image->rawBytes.assign(data, data + size);
    image->width = bm.width;
    image->height = bm.height;
    return true;
}

}

bool renderMermaidChart(const std::string& source, ImageData* image) {
    Chart chart;
    if (source.size() > 16384 || currentJobCancelled()) return false;
    Flow flow;
    const bool bar = parseChart(source, chart);
    if (!bar && !parseFlow(source, flow)) return false;
    std::unique_ptr<fz_context, decltype(&fz_drop_context)> ctx(
        fz_new_context(nullptr, nullptr, 0), fz_drop_context);
    if (!ctx) return false;
    FontFace latin, cjk;
    int len = 0, index = 0;
    auto* bytes = fz_lookup_base14_font(ctx.get(), "Helvetica", &len);
    if (!bytes || !latin.openFromMemory(bytes, len)) return false;
    bytes = fz_lookup_cjk_font(ctx.get(), FZ_ADOBE_GB, &len, &index);
    if (!bytes || !cjk.openFromMemory(bytes, len, index)) return false;
    Bitmap8 bm;
    if (bar) {
        if (!drawChart(chart, latin, cjk, bm)) return false;
        image->altText = chart.title;
    } else {
        if (!drawFlow(flow, latin, cjk, bm)) return false;
        image->altText = flow.nodes.front().text;
    }
    if (!encodePng(ctx.get(), bm, image)) return false;
    return true;
}

}
