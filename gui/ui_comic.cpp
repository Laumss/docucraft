#include "ui_comic.h"
#include "ui_i18n.h"
#include <imgui.h>
#include <algorithm>

namespace desktop {
void comicPanel(Form& f) {
    auto& c = f.comic;
    ImGui::SeparatorText(tr("Presets", "默认预设"));
    if (ImGui::Button(tr("Single", "单页"))) { c.spread = 0; c.split = 0; }
    ImGui::SameLine();
    if (ImGui::Button(tr("Split LTR", "双页拆开(左→右)"))) { c.spread = 0; c.split = 2; }
    ImGui::SameLine();
    if (ImGui::Button(tr("Split RTL", "双页拆开(右→左)"))) { c.spread = 0; c.split = 1; }
    if (ImGui::Button(tr("Pair LTR", "拼双页(左→右)"))) { c.spread = 1; c.split = 0; }
    ImGui::SameLine();
    if (ImGui::Button(tr("Pair RTL", "拼双页(右→左)"))) { c.spread = 2; c.split = 0; }

    ImGui::SeparatorText(tr("Comic pages", "漫画页面"));
    ImGui::Combo(tr("Dithering", "灰阶抖动"), &c.dither,
        tr("Off\0Bayer\0Floyd-Steinberg\0", "关闭\0Bayer\0Floyd-Steinberg\0"));
    ImGui::SliderInt(tr("Tone", "色调"), &c.tone, -10, 10, "%d", ImGuiSliderFlags_AlwaysClamp);
    ImGui::SliderInt(tr("JPEG quality", "JPEG 质量"), &f.quality, 50, 100, "%d", ImGuiSliderFlags_AlwaysClamp);
    ImGui::Checkbox(tr("Skip blank pages", "跳过空白页"), &c.skipBlank);
    ImGui::SeparatorText(tr("Layout", "排版"));
    ImGui::SliderInt(tr("Top and bottom margin", "上下留白"), &c.margin, 0, 25, "%d%%", ImGuiSliderFlags_AlwaysClamp);
    ImGui::Combo(tr("Pair pages", "拼合双页"), &c.spread,
        tr("Off\0Left to right\0Right to left\0", "关闭\0左到右\0右到左\0"));
    if (c.spread) ImGui::TextDisabled("%s", tr("Cover and wide pages stay separate.", "封面与宽页保持独立。"));
    ImGui::BeginDisabled(c.spread != 0);
    ImGui::Combo(tr("Split wide pages", "拆分宽页"), &c.split,
        tr("Off\0Right side first\0Left side first\0", "关闭\0右侧在前 (日漫)\0左侧在前 (欧美)\0"));
    ImGui::EndDisabled();
    ImGui::Checkbox(tr("Resize pages", "缩放页面尺寸"), &c.resize);
    if (!c.resize) return;
    if (ImGui::Button("1404 x 1872")) { c.width = 1404; c.height = 1872; }
    ImGui::SameLine();
    if (ImGui::Button("1920 x 2560")) { c.width = 1920; c.height = 2560; }
    ImGui::InputInt(tr("Width", "宽度"), &c.width, 0);
    ImGui::InputInt(tr("Height", "高度"), &c.height, 0);
    c.width = std::clamp(c.width, 1, 16384);
    c.height = std::clamp(c.height, 1, 16384);
    if (c.width * c.height > 64 * 1024 * 1024)
        ImGui::TextColored({.7f,.15f,.12f,1}, "%s", tr("Target exceeds 64 megapixels.", "目标像素超过 6400 万。"));
}
}
