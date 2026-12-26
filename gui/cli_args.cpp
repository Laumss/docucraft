#include "cli_runner.h"
#include <docucraft/presets.h>

#include <algorithm>
#include <charconv>
#include <cmath>

namespace desktop {
void Args::flag(const std::string& key, bool enabled) {
    if (enabled) values.push_back(key);
}

void Args::add(const std::string& key, const std::string& value) {
    if (value.find('\0') != std::string::npos) throw std::invalid_argument("Invalid argument");
    if (!value.empty()) values.insert(values.end(), {key, value});
}

void Args::add(const std::string& key, double value) {
    if (!std::isfinite(value)) throw std::invalid_argument("Invalid number");
    char buf[64];
    auto result = std::to_chars(buf, buf + sizeof(buf), value, std::chars_format::fixed, 4);
    if (result.ec != std::errc{}) throw std::invalid_argument("Number too large");
    auto last = result.ptr;
    while (last[-1] == '0') --last;
    if (last[-1] == '.') --last;
    add(key, std::string(buf, last));
}

bool Args::has(const std::string& key) const {
    return std::find(values.begin(), values.end(), key) != values.end();
}

std::string Args::get(const std::string& key) const {
    auto it = std::find(values.begin(), values.end(), key);
    return it == values.end() || ++it == values.end() ? "" : *it;
}

namespace {
Args job(const std::string& input, const std::string& output) {
    Args a;
    a.add("--job-id", "gui");
    a.add("--input", input);
    a.add("--output", output);
    return a;
}

void comicOptions(Args& a, const Comic& c) {
    if (c.dither) a.add("--dither", c.dither == 1 ? "bayer" : "fs");
    if (c.tone) a.add("--comic-tone", c.tone);
    a.flag("--comic-keep-blank", !c.skipBlank);
    if (c.margin > 0) a.add("--comic-margin", std::min(25, c.margin));
    if (c.spread) a.add("--comic-spread", c.spread == 1 ? "ltr" : "rtl");
    else if (c.split) a.add("--comic-split", c.split == 1 ? "rtl" : "ltr");
    if (c.resize) a.add("--resize", std::to_string(c.width) + "x" + std::to_string(c.height));
}

void margins(Args& a, float horizontal, float vertical) {
    a.add("--margin-left", horizontal);
    a.add("--margin-right", horizontal);
    a.add("--margin-top", vertical);
    a.add("--margin-bottom", vertical);
}

void textOptions(Args& a, const Form& form, double scale) {
    auto font = [&](std::string key, const Font& f) {
        if (f.path.empty()) a.add(key + "-family", f.family);
        else a.add(key, f.path);
    };
    font("--font", form.main);
    font("--font-kai", form.kai);
    font("--font-sans", form.sans);
    a.add("--font-size", form.fontSize * 2.0 * scale);
    if (form.preset > 0 && form.preset <= docucraft::kReadingPresetCount &&
        std::string(docucraft::kReadingPresets[form.preset - 1].name) == "note")
        a.add("--preset", "note");
    else
        margins(a, form.horizontal, form.vertical);
    a.add("--line-height", form.rtl ? form.verticalLeading : form.leading);
    a.add("--paragraph-spacing", form.ruling && !form.rtl ? 0 : form.gap);
    a.add("--indent", form.indent);
    a.flag("--vertical", form.rtl);
    a.flag("--split-landscape", !form.rtl && form.spread);
    a.flag("--white-text", form.night);
    a.flag(form.bold ? "--bold" : "--no-bold");
    a.flag("--footer", form.footer);
    a.flag("--no-ruling", !form.ruling);
    if (form.ruling == 2) a.add("--ruling-style", "dashed");
    if (form.zh) a.add("--zh-convert", form.zh == 1 ? "s2t" : "t2s");
    a.add("--background", form.background);
    a.add("--contrast", form.contrast / 20.);
    a.add("--stroke", form.stroke / 100.);
    a.add("--image-contrast", form.picture / 20.);
}

void rasterTone(Args& a, const Pdf& pdf) {
    a.add("--pdf-gamma", 1.5 + pdf.stroke * .15);
    a.add("--pdf-stroke", pdf.stroke * .01);
    a.add("--pdf-contrast", 1.0 + pdf.ink * .1);
    a.add("--pdf-fill-tone", pdf.fill * .1);
    a.add("--pdf-image-contrast", pdf.picture * .05);
    a.add("--pdf-watermark", pdf.watermark ? 256 - 8 * pdf.watermark : 0);
    a.flag("--white-text", pdf.night);
}

void pageOptions(Args& a, const Form& f, int width, int height) {
    bool raster = f.effective() == Mode::Raster;
    bool comic = f.effective() == Mode::Comic;
    int tier = std::clamp((f.quality + 2) / 5, 15, 20) * 5;
    int quality = raster ? 95 : comic ? std::clamp(f.quality, 50, 100) : tier;
    double scale = raster ? 1.0 : (tier - 50) / 50.;
    a.add("--quality", quality);
    a.add("--page-width", width ? width : std::lround(f.pageWidth * scale));
    a.add("--page-height", height ? height : std::lround(f.pageHeight * scale));
    a.flag("--reverse-pages", f.reverse);
    a.flag("--no-bookmarks", !f.bookmarks);
    if (comic) comicOptions(a, f.comic);
    else if (raster) rasterTone(a, f.pdf);
    else textOptions(a, f, width ? double(width) / std::max(1, f.pageWidth) : scale);
}
}

void rasterLayout(Args& a, const Pdf& p) {
    a.flag(p.trim ? "--pdf-trim" : "--pdf-no-trim");
    a.add("--pdf-header-cut", p.header);
    a.add("--pdf-footer-cut", p.footer);
    if (p.columns) a.add("--pdf-columns", "auto");
    margins(a, p.horizontal, p.vertical);
    a.flag("--pdf-landscape", p.landscape);
    a.flag("--split-landscape", p.spread);
    if (p.spacing >= 1 && p.spacing <= 3)
        a.add("--pdf-preset", docucraft::kReadingPresets[p.spacing - 1].name);
}

Args convertArgs(const Form& f, int width, int height) {
    auto a = job(f.input, f.output);
    if (f.mode == Mode::Print) {
        a.flag("--print");
        a.add("--paper", f.print.paper == 1 ? "A5" : f.print.paper == 2 ? "A6" : "A4");
        a.add("--print-layout", f.print.layout == 1 ? "2up" : f.print.layout == 2 ? "4up" : "single");
        a.add("--print-dpi", f.print.dpi);
        a.add("--print-quality", f.quality);
        return a;
    }
    a.flag("--comic", f.mode == Mode::Comic);
    a.flag("--text", f.mode == Mode::Text);
    pageOptions(a, f, width, height);
    if (extension(f.input) == ".pdf" && f.effective() != Mode::Comic) {
        const auto& p = f.pdf;
        a.flag(f.mode == Mode::Raster ? "--pdf-raster" : "--pdf-reflow");
        a.flag("--pdf-ocr", p.ocr);
        a.flag("--pdf-ignore-text", p.ignore);
        if (f.mode == Mode::Raster) {
            rasterLayout(a, p);
        } else {
            a.flag(p.trim ? "--pdf-trim" : "--pdf-no-trim");
            a.add("--pdf-header-cut", p.header);
            a.add("--pdf-footer-cut", p.footer);
            if (p.columns) a.add("--pdf-columns", "auto");
        }
    }
    return a;
}

Args previewArgs(const Form& f, const std::string& path, int index, const std::string& samplePdf) {
    auto a = job({}, {});
    const Mode mode = f.effective();
    if (!samplePdf.empty() && (mode == Mode::Raster || mode == Mode::Comic)) {
        a.add("--input", samplePdf);
        a.add("--preview-document", path);
        a.add("--page-index", index);
        pageOptions(a, f, 0, 0);
        if (mode == Mode::Raster) {
            a.flag("--pdf-raster");
            rasterLayout(a, f.pdf);
        } else {
            a.flag("--comic");
        }
        return a;
    }
    switch (mode) {
        case Mode::Raster: a.add("--preview-pdf-tone", path); break;
        case Mode::Comic:
            a.add("--preview-comic", path);
            a.add("--page-index", index);
            break;
        case Mode::Text:
            a.add("--preview-text", path);
            a.add("--locale", "en");
            break;
        default: return {};
    }
    pageOptions(a, f, 0, 0);
    return a;
}

// Device path strings identify aliases only. PC-readable paths always come from
// the local form or the uploaded slots scoped to this job.
Args phoneArgs(const std::string& input, const std::string& output, const json& o,
               const Assets& files, const std::string& fallback, const std::optional<Form>& pc) {
    if (!validNumbers(o)) throw std::invalid_argument("Numeric option out of range");
    const int w = o.value("pageWidth", 1920), h = o.value("pageHeight", 2560);
    const bool comic = extension(output) == ".cbz" || o.value("comicMode", false);
    const bool raster = o.value("pdfMode", "") == "raster" && extension(input) == ".pdf";
    if (pc) {
        Form f = *pc;
        f.input = input;
        f.output = output;
        f.mode = comic ? Mode::Comic : raster ? Mode::Raster : Mode::Text;
        auto args = convertArgs(f, w, h);
        args.flag("--ocr-by-content", !comic && extension(input) == ".pdf");
        return args;
    }
    auto a = job(input, output);
    a.add("--quality", o.value("jpegQuality", 90));
    if (comic) {
        a.flag("--comic");
        Comic c;
        c.dither = o.value("ditherAlgo", 0);
        c.skipBlank = o.value("comicSkipBlank", true);
        c.tone = o.value("comicTone", 0);
        c.margin = o.value("comicMarginPercent", 0);
        c.spread = o.value("comicSpread", 0);
        c.split = o.value("comicSplitSpread", 0);
        c.width = o.value("comicResizeW", 0);
        c.height = o.value("comicResizeH", 0);
        c.resize = c.width > 0 && c.height > 0;
        comicOptions(a, c);
        a.add("--dither-levels", o.value("ditherLevels", 16));
        return a;
    }

    a.flag("--ocr-by-content", extension(input) == ".pdf");
    auto asset = [&](const std::string& slot) {
        auto it = files.find(slot);
        return it == files.end() ? std::string{} : it->second;
    };
    auto font = asset("font");
    if (font.empty()) font = fallback;
    if (font.empty()) a.add("--font-family", "Microsoft YaHei");
    else a.add("--font", font);
    a.add("--font-sans", asset("fontSans"));
    a.add("--font-kai", asset("fontKai"));
    a.add("--font-fallback", asset("fontFallback"));
    a.add("--background", asset("background"));
    auto kai = o.value("fontPathKai", "");
    if (!kai.empty() && kai == o.value("fontPathMono", "")) a.add("--font-mono", asset("fontKai"));

    a.flag("--text", !raster);
    a.add("--page-width", w);
    a.add("--page-height", h);
    const auto size = o.value("fontSize", 44.);
    a.add("--font-size", size);
    a.add("--preset", o.value("preset", "publish"));
    a.flag("--vertical", o.value("orientation", "") == "vertical-rtl");
    auto optional = [&](std::string field, std::string key) {
        if (o.contains(field)) a.add(key, o.at(field).get<double>());
    };
    for (std::string edge : {"Left", "Right", "Top", "Bottom"}) {
        auto name = "margin" + edge;
        edge[0] += 'a' - 'A';
        optional(name + "U", "--margin-" + edge);
        optional(name, "--margin-" + edge + "-px");
    }
    optional("lineHeightMul", "--line-height");
    optional("firstLineIndentChars", "--indent");
    if (o.contains("paragraphSpacing"))
        a.add("--paragraph-spacing", o.value("paragraphSpacing", 0.) / std::max(1., size));
    a.flag("--white-text", o.value("whiteText", false));
    a.flag("--split-landscape", o.value("splitLandscape", false));
    a.flag("--reverse-pages", o.value("reversePages", false));
    a.flag("--no-bookmarks", !o.value("embedBookmarks", true));
    a.flag(o.value("syntheticBold", false) ? "--bold" : "--no-bold");
    a.flag("--footer", o.value("footerProgress", false));
    a.add("--ruling-style", o.value("rulingStyle", ""));
    a.flag("--no-ruling", !o.value("drawRuling", true));
    auto zh = o.value("zhConvert", "");
    if (zh == "s2t" || zh == "t2s") a.add("--zh-convert", zh);
    a.add("--contrast", o.value("contrastBoost", .1));
    a.add("--stroke", o.value("strokeExpand", 0.));
    a.add("--image-contrast", o.value("imageContrastBoost", 0.));

    a.flag(raster ? "--pdf-raster" : "--pdf-reflow");
    a.flag(o.value("pdfTrim", true) ? "--pdf-trim" : "--pdf-no-trim");
    a.flag("--pdf-landscape", o.value("pdfLandscape", false));
    a.flag("--pdf-ocr", o.value("pdfOcr", false));
    a.flag("--pdf-ignore-text", o.value("pdfIgnoreText", false));
    a.add("--pdf-header-cut", o.value("pdfHeaderCutPercent", -1));
    a.add("--pdf-footer-cut", o.value("pdfFooterCutPercent", -1));
    a.add("--pdf-max-output-pages", o.value("pdfMaxOutputPages", 0));
    a.add("--pdf-watermark", o.value("pdfWatermarkThreshold", 0));
    a.add("--pdf-gamma", o.value("pdfGamma", 0.));
    a.add("--pdf-stroke", o.value("pdfStroke", 0.));
    a.add("--pdf-image-contrast", o.value("pdfImageContrast", 0.));
    a.add("--pdf-scan-clarity", o.value("pdfScanClarity", 0));
    a.add("--pdf-scan-clean", o.value("pdfScanClean", 0));
    a.add("--pdf-fill-tone", o.value("pdfFillTone", 0.));
    a.add("--pdf-contrast", o.value("pdfContrast", 1.));
    if (o.value("pdfColumns", 0) > 0) a.add("--pdf-columns", "auto");
    auto preset = o.value("pdfPreset", "");
    if (docucraft::findReadingPreset(preset.c_str())) a.add("--pdf-preset", preset);
    return a;
}
}
