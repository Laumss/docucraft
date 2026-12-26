#include "ui_pdf.h"
#include "ui_i18n.h"
#include <docucraft/presets.h>
#include <imgui.h>
#include <algorithm>
#include <cmath>

namespace desktop {
namespace {
void applyPdfPreset(Pdf& p, int index) {
    p.stroke = 0;
    p.ink = 0;
    p.fill = 0;
    p.picture = 0;
    p.watermark = 0;
    p.night = false;
    p.columns = false;
    p.spread = false;
    p.trim = true;
    p.header = 0;
    p.footer = 0;
    switch (index) {
        case 1: p.stroke = 3; p.ink = 4; break;            // Darken
        case 2: p.columns = true; break;                   // Paper columns
        case 3: p.night = true; break;                     // Invert
        case 4: p.spread = true; p.landscape = false; break; // Book spread
        case 5: p.header = -1; p.footer = -1; break;       // Compact
        default: break;                                    // Clear
    }
}
}  // namespace

bool editMargins(float& horizontal, float& vertical) {
    auto adjust = [](const char* name, float& value, float minimum) {
        if (!ImGui::SliderFloat(name, &value, minimum, 40.f, "%.1f u", ImGuiSliderFlags_AlwaysClamp))
            return false;
        value = std::min(40.f, minimum + std::round(value - minimum));
        return true;
    };
    bool edited = adjust(tr("Horizontal margin", "左右边距"), horizontal, docucraft::kMinHorizontalMarginU);
    return adjust(tr("Vertical margin", "上下边距"), vertical, docucraft::kMinTopBottomMarginU) || edited;
}

void pdfPanel(Pdf& p, bool raster) {
    constexpr auto clamp = ImGuiSliderFlags_AlwaysClamp;
    if (raster) {
        ImGui::SeparatorText(tr("Presets", "默认预设"));
        const char* names[] = {
            tr("Clear", "清晰文字"),
            tr("Darken", "浅字加深"),
            tr("Paper columns", "论文分栏"),
            tr("Invert", "黑底白字"),
            tr("Book spread", "横屏双页"),
            tr("Compact", "压缩页面"),
        };
        for (int i = 0; i < 6; ++i) {
            if (i % 3 != 0) ImGui::SameLine();
            if (ImGui::Button(names[i])) applyPdfPreset(p, i);
        }
        ImGui::SeparatorText(tr("Original-page tones", "原页色调"));
        ImGui::SliderInt(tr("Stroke weight", "笔画加粗"), &p.stroke, 0, 10, "%d", clamp);
        ImGui::SliderInt(tr("Ink density", "墨色加深"), &p.ink, -5, 16, "%d", clamp);
        ImGui::SliderInt(tr("Background shade", "底纹深浅"), &p.fill, -10, 10, "%d", clamp);
        ImGui::SliderInt(tr("Image contrast", "图片对比度"), &p.picture, -10, 20, "%d", clamp);
        ImGui::TextWrapped("%s", tr(
            "Full-page scans and monochrome images follow the ink controls.",
            "整页扫描件和黑白图片会随墨色参数一起调整。"));
        ImGui::SliderInt(tr("Watermark whitening", "去水印"), &p.watermark, 0, 16, "%d", clamp);
        ImGui::Checkbox(tr("Night invert", "黑底白字"), &p.night);
    }
    ImGui::SeparatorText(tr("PDF source", "PDF 来源"));
    ImGui::Checkbox(tr("Recognize text (OCR)", "识别文字 (OCR)"), &p.ocr);
    ImGui::Checkbox(tr("Ignore source text layer", "忽略原文字层"), &p.ignore);
    if (p.ignore) ImGui::TextWrapped("%s", p.ocr
        ? tr("OCR will run on every page.", "将对每一页执行 OCR 识别。")
        : tr("Without OCR the original searchable text will be discarded.", "未开启 OCR 时将丢弃原可选文字层。"));
    if (!raster) return;
    ImGui::SeparatorText(tr("Page layout", "页面排版"));
    if (ImGui::Checkbox(tr("Landscape document", "横屏文档"), &p.landscape) && p.landscape) p.spread = false;
    if (ImGui::Checkbox(tr("Book spread", "横屏双页拼版"), &p.spread) && p.spread) p.landscape = false;
    ImGui::Checkbox(tr("Trim white border", "自动裁白边"), &p.trim);
    ImGui::Checkbox(tr("Detect two columns", "论文分栏"), &p.columns);
    ImGui::Combo(tr("Line spacing", "行距预设"), &p.spacing,
        tr("Original\0Web\0Publish\0Fresh\0", "原版\0网页\0出版\0清爽\0"));
    editMargins(p.horizontal, p.vertical);
    auto crop = [](const char* label, int& value) {
        const char* fmt = value == -1 ? tr("Auto", "自动") : value ? "%d%%" : tr("Keep", "保留");
        ImGui::SliderInt(label, &value, -1, 29, fmt, ImGuiSliderFlags_AlwaysClamp);
    };
    crop(tr("Header cut", "页眉裁剪"), p.header);
    crop(tr("Footer cut", "页脚裁剪"), p.footer);
}
}
