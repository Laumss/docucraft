#include "ui_convert.h"
#include "ui_i18n.h"
#include "ui_main.h"
#include "ui_pdf.h"
#include "ui_comic.h"
#include "win32_platform.h"
#include <docucraft/presets.h>
#include <imgui.h>
#include <imgui_stdlib.h>

namespace desktop {
namespace {
constexpr auto clamp = ImGuiSliderFlags_AlwaysClamp;

void modeButton(Form& f, Mode mode, const char* label) {
    if (ImGui::RadioButton(label, f.mode == mode) && f.mode != mode) {
        f.mode = mode;
        f.output = f.outputName();
    }
}

void chooseFile(App& app) {
    auto& f = app.form;
    const bool printing = f.mode == Mode::Print;
    if (ImGui::RadioButton(tr("Convert document", "转换文档"), !printing) && printing) {
        f.mode = Mode::Text;
        app.select({});
    }
    ImGui::SameLine();
    if (ImGui::RadioButton(tr("Note print", "笔记打印"), printing) && !printing) {
        f.mode = Mode::Print;
        app.select({});
    }

    ImGui::TextUnformatted(f.mode == Mode::Print ? tr("Folder of page images", "图片文件夹") : tr("Source file", "源文件"));
    const float width = -ImGui::GetFontSize() * 5.2f;
    ImGui::SetNextItemWidth(width);
    auto input = f.input;
    if (ImGui::InputTextWithHint("##input", tr("Browse or drop a file here", "浏览或拖入文件"), &input))
        app.select(std::move(input));
    ImGui::SameLine();
    if (ImGui::Button(tr("Browse##input", "浏览##input"))) {
        auto file = browse(f.mode == Mode::Print ? Dialog::Folder : Dialog::Book);
        if (!file.empty()) app.select(file);
    }
    auto ext = extension(f.input);
    if (f.mode != Mode::Print) {
        if (palmBook(f.input)) {
            modeButton(f, Mode::Auto, tr("Auto", "自动"));
            ImGui::SameLine();
        }
        if (ext != ".zip" && ext != ".cbz") modeButton(f, Mode::Text, tr("Text reflow PDF", "重排 PDF"));
        if (ext == ".pdf" || ext.empty()) {
            ImGui::SameLine();
            modeButton(f, Mode::Raster, tr("Original-page PDF", "原页 PDF"));
        }
        if (ext == ".pdf" || ext == ".epub" || ext.empty() || palmBook(f.input)) ImGui::SameLine();
        if (ext == ".pdf" || ext == ".epub" || ext.empty() || palmBook(f.input) ||
            ext == ".cbz" || ext == ".zip") modeButton(f, Mode::Comic, tr("Comic CBZ", "漫画 CBZ"));
    }
    if (f.mode == Mode::Auto) {
        if (f.detected == Mode::Auto)
            ImGui::TextDisabled("%s", tr("Awaiting identification. You can also choose a mode manually.", "等待识别，也可手动选择模式。"));
        else ImGui::TextDisabled(tr("Detected %s", "已识别为 %s"),
            f.detected == Mode::Text ? tr("text", "文字书") : tr("comic", "漫画"));
    }
    ImGui::TextUnformatted(tr("Output", "输出"));
    ImGui::SetNextItemWidth(width);
    ImGui::InputText("##output", &f.output);
    ImGui::SameLine();
    ImGui::BeginDisabled(f.effective() == Mode::Auto);
    if (ImGui::Button(tr("Browse##output", "浏览##output"))) {
        auto file = browse(f.effective() == Mode::Comic ? Dialog::SaveComic : Dialog::SavePdf);
        if (!file.empty()) f.output = file;
    }
    ImGui::EndDisabled();
}

void pageSize(Form& f) {
    ImGui::SeparatorText(tr("Canvas", "画布"));
    bool landscape = f.pageWidth > f.pageHeight;
    if (ImGui::RadioButton(tr("Portrait", "竖屏"), !landscape) && landscape) std::swap(f.pageWidth, f.pageHeight);
    ImGui::SameLine();
    if (ImGui::RadioButton(tr("Landscape", "横屏"), landscape) && !landscape) std::swap(f.pageWidth, f.pageHeight);
    static constexpr int widths[] = {1440, 1920, 2400};
    int w = std::min(f.pageWidth, f.pageHeight);
    int resolution = w == 1440 ? 0 : w == 2400 ? 2 : 1;
    if (ImGui::Combo(tr("Resolution", "分辨率"), &resolution, "1440 x 1920\0" "1920 x 2560\0" "2400 x 3200\0")) {
        bool wide = f.pageWidth > f.pageHeight;
        f.pageWidth = widths[resolution];
        f.pageHeight = f.pageWidth * 4 / 3;
        if (wide) std::swap(f.pageWidth, f.pageHeight);
    }
    if (f.effective() == Mode::Raster) {
        ImGui::TextDisabled("%s", tr("Full canvas at JPEG quality 95", "满画幅 JPEG 质量 95"));
    } else {
        int level = std::clamp((f.quality - 73) / 5, 0, 5);
        if (ImGui::Combo(tr("Image quality", "图像质量"), &level, "75%\0" "80%\0" "85%\0" "90%\0" "95%\0" "100%\0"))
            f.quality = 75 + level * 5;
        auto page = convertArgs(f);
        ImGui::TextDisabled(tr("Output  %s x %s px", "输出  %s x %s 像素"), page.get("--page-width").c_str(),
                            page.get("--page-height").c_str());
    }
}

void filePicker(const char* label, std::string& value, Dialog type) {
    ImGui::TextUnformatted(label);
    ImGui::PushID(label);
    ImGui::SetNextItemWidth(-ImGui::GetFontSize() * 5.2f);
    ImGui::InputText("##path", &value);
    ImGui::SameLine();
    if (ImGui::Button(tr("Browse", "浏览"))) {
        auto file = browse(type);
        if (!file.empty()) value = file;
    }
    ImGui::PopID();
}

void typography(App& app) {
    auto& f = app.form;
    ImGui::SeparatorText(tr("Presets", "默认预设"));
    const int presetCount = docucraft::kReadingPresetCount;
    const char* zhPresetNames[] = {"网络", "出版", "清爽", "笔记"};
    for (int i = 0; i < presetCount; ++i) {
        if (i > 0) ImGui::SameLine();
        const char* btn = (uiLang() == UiLang::Zh && i < 4)
            ? zhPresetNames[i]
            : docucraft::kReadingPresets[i].displayName;
        if (ImGui::Button(btn)) f.applyPreset(i + 1);
    }
    ImGui::SameLine();
    if (ImGui::Button(tr("Vertical RTL", "竖排出版"))) f.applyPreset(presetCount + 1);

    ImGui::SeparatorText(tr("Typography", "排版"));
    const bool zh = uiLang() == UiLang::Zh;
    std::vector<const char*> names;
    names.push_back(tr("Custom", "自定义"));
    for (int i = 0; i < presetCount; ++i) {
        names.push_back((zh && i < 4) ? zhPresetNames[i] : docucraft::kReadingPresets[i].displayName);
    }
    names.push_back(tr("Vertical RTL (publish)", "竖排右翻 (出版)"));
    if (ImGui::Combo(tr("Preset", "预设"), &f.preset, names.data(), int(names.size()))) f.applyPreset(f.preset);
    ImGui::SliderInt(tr("Font size", "字号"), &f.fontSize, 18, 37, "%d", clamp);
    int usable = f.pageWidth - 2 * docucraft::horizontalMarginUToPx(f.horizontal, f.pageWidth, f.pageHeight);
    ImGui::TextDisabled(tr("At full size  %d px, about %d characters per line", "满画幅约 %d 像素，每行约 %d 字"),
                         f.fontSize * 2, usable / (f.fontSize * 2));
    auto snap = [](const char* label, float& value, float min, float max, float step) {
        if (!ImGui::SliderFloat(label, &value, min, max, "%.2f", clamp)) return false;
        value = min + std::round((value - min) / step) * step;
        return true;
    };
    bool edited = editMargins(f.horizontal, f.vertical);
    edited |= f.rtl ? snap(tr("Line height", "行高"), f.verticalLeading, 1.5, 2, .05f)
                    : snap(tr("Line height", "行高"), f.leading, 1, 2.5, .25f);
    if (f.ruling && !f.rtl) ImGui::TextDisabled("%s", tr("Paragraph spacing follows ruling lines.", "段距随底纹线自动对齐。"));
    else edited |= snap(tr("Paragraph spacing", "段距"), f.gap, 0, 2, .25f);
    edited |= ImGui::SliderInt(tr("First line indent", "首行缩进"), &f.indent, 0, 3, "%d", clamp);
    if (edited) f.preset = 0;
    if (f.rtl) ImGui::Checkbox(tr("Reverse page turn", "反向翻页"), &f.reverse);
    else ImGui::Checkbox(tr("Book spread", "横屏双页拼版"), &f.spread);
    if (ImGui::CollapsingHeader(tr("Fonts", "字体"), ImGuiTreeNodeFlags_DefaultOpen)) {
        ImGui::TextWrapped("%s", tr("A font file takes priority over its family name.", "指定字体文件时优先于字体名称。"));
        ImGui::InputText(tr("Main family", "主字体名"), &f.main.family);
        filePicker(tr("Main font file", "主字体文件"), f.main.path, Dialog::Font);
        ImGui::InputText(tr("Sans family", "无衬线字体名"), &f.sans.family);
        filePicker(tr("Sans font file", "无衬线字体文件"), f.sans.path, Dialog::Font);
        ImGui::InputText(tr("Kai family", "楷体/等宽字体名"), &f.kai.family);
        filePicker(tr("Kai font file", "楷体/等宽字体文件"), f.kai.path, Dialog::Font);
        if (ImGui::Button(tr("Inspect matching fonts", "检查匹配字体"))) app.launch(true);
    }
    ImGui::SeparatorText(tr("Appearance", "外观"));
    ImGui::Combo(tr("Ruling lines", "底纹线"), &f.ruling,
        tr("Off\0Dotted\0Dashed\0", "关闭\0点线\0虚线\0"));
    ImGui::Combo(tr("Chinese conversion", "简繁转换"), &f.zh,
        tr("Off\0Simplified to traditional\0Traditional to simplified\0", "关闭\0简体转繁体\0繁体转简体\0"));
    ImGui::Checkbox(tr("Synthetic bold", "自动加粗"), &f.bold);
    ImGui::SameLine();
    ImGui::Checkbox(tr("Footer progress", "页脚进度"), &f.footer);
    ImGui::Checkbox(tr("Night invert", "黑底白字"), &f.night);
    filePicker(tr("Background image", "背景图片"), f.background, Dialog::Background);
    ImGui::SliderInt(tr("Contrast", "对比度"), &f.contrast, 0, 20, "%d", clamp);
    ImGui::SliderInt(tr("Stroke", "笔画加粗"), &f.stroke, 0, 10, "%d", clamp);
    ImGui::SliderInt(tr("Image contrast", "图片对比度"), &f.picture, -10, 20, "%d", clamp);
}

void printPanel(Form& f) {
    ImGui::SeparatorText(tr("Note print", "笔记打印"));
    ImGui::Combo(tr("Paper", "纸张"), &f.print.paper, "A4\0A5\0A6\0");
    ImGui::Combo(tr("Layout", "版式"), &f.print.layout,
        tr("Single page\0Two per sheet\0Four per sheet\0", "单页\0一页两版\0一页四版\0"));
    if (f.print.layout) ImGui::TextDisabled("%s", tr("Multiple pages per sheet use A4 paper.", "多版拼印默认使用 A4 纸张。"));
    ImGui::SliderInt("DPI", &f.print.dpi, 150, 600, "%d", clamp);
    ImGui::SliderInt(tr("JPEG quality", "JPEG 质量"), &f.quality, 50, 100, "%d", clamp);
}
}

void drawConversion(App& app) {
    Form& f = app.form;
    ImGui::BeginDisabled(app.busy());
    ImGui::PushItemWidth(ImGui::GetContentRegionAvail().x * .53f);
    chooseFile(app);
    auto mode = f.effective();
    if (mode == Mode::Print) printPanel(f);
    if (mode == Mode::Comic) comicPanel(f);
    if (mode == Mode::Raster || mode == Mode::Text) {
        pageSize(f);
        ImGui::Checkbox(tr("Bookmarks", "保留书签"), &f.bookmarks);
        if (mode == Mode::Raster || extension(f.input) == ".pdf") pdfPanel(f.pdf, mode == Mode::Raster);
        if (mode == Mode::Text) typography(app);
    }
    ImGui::PopItemWidth();
    ImGui::EndDisabled();
}
}
