#include "ui_main.h"
#include "ui_convert.h"
#include "ui_i18n.h"
#include "win32_platform.h"
#include <windows.h>
#include <GL/gl.h>
#include <imgui.h>
#include <algorithm>
#include <charconv>
#include <fstream>

namespace desktop {
namespace {
template<class T> bool done(std::future<T>& task) {
    return task.valid() && task.wait_for(std::chrono::seconds(0)) == std::future_status::ready;
}

Preview::Page sample(const Args& args, const std::string& path, const Cancel& stop) {
    struct Scratch {
        fs::path path;
        ~Scratch() { std::error_code ec; fs::remove(path, ec); }
    } scratch{fs::u8path(path)};
    Preview::Page page;
    std::string last;
    int code = runCli(args, stop, [&](const std::string& line) {
        last = line;
        if (line.rfind("sample pages: ", 0) == 0)
            std::from_chars(line.data() + 14, line.data() + line.size(), page.pages);
    });
    if (code) throw std::runtime_error("Preview failed. " + last);
    std::ifstream stream(scratch.path, std::ios::binary);
    int max;
    std::string magic;
    if (!(stream >> magic >> page.width >> page.height >> max) || magic != "P5" || max != 255 ||
        page.width < 1 || page.height < 1 || page.width > 3200 || page.height > 3200 ||
        stream.get() != '\n') throw std::runtime_error("Invalid preview image");
    page.pixels.resize(page.width * page.height);
    if (!stream.read(reinterpret_cast<char*>(page.pixels.data()), page.pixels.size()))
        throw std::runtime_error("Incomplete preview image");
    return page;
}

void upload(unsigned& texture, Preview::Page& p) {
    if (!texture) glGenTextures(1, &texture);
    glBindTexture(GL_TEXTURE_2D, texture);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_LUMINANCE, p.width, p.height,
                 0, GL_LUMINANCE, GL_UNSIGNED_BYTE, p.pixels.data());
    glBindTexture(GL_TEXTURE_2D, 0);
    p.pixels.clear();
}

Mode detect(std::string input, const Cancel& cancel) {
    Mode detected = Mode::Auto;
    auto status = runCli({{"--job-id","gui","--detect-mode",input}}, cancel, [&](const std::string& line) {
        if (line == "comic") detected = Mode::Comic;
        if (line == "text") detected = Mode::Text;
    });
    return status ? Mode::Auto : detected;
}
}

Preview::~Preview() {
    stop = true;
    if (render.valid()) render.wait();
    // The GL texture belongs to the platform's window context.
}

static std::string bundledSample(Mode mode) {
    const char* name = mode == Mode::Raster ? "sample_paper.pdf" :
                       mode == Mode::Comic ? "sample_comic.pdf" : nullptr;
    if (!name) return {};
    wchar_t exe[MAX_PATH]{};
    DWORD n = GetModuleFileNameW(nullptr, exe, MAX_PATH);
    if (n == 0 || n >= MAX_PATH) return {};
    fs::path candidate = fs::path(exe).parent_path() / "samples" / name;
    std::error_code ec;
    return fs::is_regular_file(candidate, ec) ? candidate.u8string() : std::string{};
}

void Preview::draw(const Form& f) {
    const Mode mode = f.effective();
    if (mode == Mode::Print || mode == Mode::Auto) {
        stop = true;
        requested = {};
        return;
    }
    if (!enabled) {
        stop = true;
        requested = {};
        return;
    }
    const std::string samplePdf = bundledSample(mode);
    auto next = previewArgs(f, path, index, samplePdf);
    if (requested.values != next.values) {
        stop = true;
        requested = std::move(next);
        due = ImGui::GetTime() + .12;
        page.width = 0;
        page.error.clear();
    }
    if (done(render)) {
        try {
            auto result = render.get();
            if (!stop && running.values == requested.values) {
                page = std::move(result);
                upload(texture, page);
            }
        } catch (const std::exception& e) {
            if (!stop) page.error = e.what();
        }
    }
    if (!render.valid() && due && ImGui::GetTime() >= due) {
        stop = false;
        due = 0;
        running = requested;
        render = std::async(std::launch::async, sample, running, path, std::cref(stop));
    }
    if (!page.error.empty()) ImGui::TextWrapped("%s", page.error.c_str());
    else if (!page.width) ImGui::TextDisabled("%s", tr("Preparing sample...", "正在生成样张..."));
    else {
        auto available = ImGui::GetContentRegionAvail();
        float scale = std::min(available.x / page.width, std::max(460.f, available.y) / page.height);
        ImGui::SetCursorPosX(ImGui::GetCursorPosX() + (available.x - page.width * scale) * .5f);
        ImGui::Image(reinterpret_cast<ImTextureID>(uintptr_t(texture)),
                     {page.width * scale, page.height * scale});
        if (ImGui::IsItemHovered()) {
            auto origin = ImGui::GetItemRectMin();
            auto mouse = ImGui::GetMousePos();
            float region = std::min<float>(240, std::min(page.width,page.height));
            float x = std::clamp((mouse.x-origin.x)/scale-region/2, 0.f, page.width-region);
            float y = std::clamp((mouse.y-origin.y)/scale-region/2, 0.f, page.height-region);
            ImGui::BeginTooltip();
            ImGui::Image(reinterpret_cast<ImTextureID>(uintptr_t(texture)), {region,region},
                         {x/page.width, y/page.height}, {(x+region)/page.width, (y+region)/page.height});
            ImGui::EndTooltip();
        }
    }
}

App::App(Settings& store) : settings(store), form(store.form()), companion(store) {
    preview.path = (settings.root / ("sample-" + randomHex(12) + ".pgm")).u8string();
}

App::~App() {
    stop = true;
    stopDetect = true;
    preview.stop = true;
    if (worker.valid()) worker.wait();
    if (detection.valid()) detection.wait();
    try { settings.saveForm(form); }
    catch (const std::exception& e) { trace(e.what()); }
}

void App::select(std::string file) {
    stopDetect = true;
    detecting.clear();
    error.clear();
    form.select(std::move(file));
}

void App::launch(bool inspect) {
    if (busy()) return;
    auto args = inspect ? Args{{"--list-fonts"}} : convertArgs(form);
    if (inspect && !form.main.family.empty()) args.values.push_back(form.main.family);
    saved = inspect ? "" : form.output;
    hasTask = true;
    inspectFonts = inspect;
    stop = false;
    progress = {};
    log.clear();
    error.clear();
    trace(inspect ? "Listing fonts" : "Conversion started");
    worker = std::async(std::launch::async, [this, args] {
        return runCli(args, stop, [this](const std::string& line) {
            std::lock_guard lock(mutex);
            progress.parse(line);
            log.push_back(line);
            if (log.size() > 4096) log.pop_front();
        });
    });
}

void App::tick() {
    companion.tick(form);
    if (done(worker)) {
        int code = -1;
        try { code = worker.get(); }
        catch (const std::exception& e) { error = e.what(); }
        progress.finish(code);
        trace("CLI exit " + std::to_string(code));
    }
    if (done(detection)) {
        try {
            Mode result = detection.get();
            if (!stopDetect) {
                form.identified(detecting, result);
                if (form.mode == Mode::Auto && result == Mode::Auto)
                    error = "Book identification failed. Choose a mode manually.";
            }
        } catch (const std::exception& e) { error = e.what(); }
    }
    if (!detection.valid() && form.mode == Mode::Auto && form.input != detecting) {
        std::error_code ec;
        if (fs::is_regular_file(fs::u8path(form.input), ec)) {
            stopDetect = false;
            detecting = form.input;
            detection = std::async(std::launch::async, detect, detecting, std::cref(stopDetect));
        }
    }
    if (ImGui::GetTime() >= nextSave && !ImGui::IsAnyItemActive()) {
        nextSave = ImGui::GetTime() + 1;
        try { settings.saveForm(form); }
        catch (const std::exception& e) { error = e.what(); }
    }
}

void App::progressPanel() {
    auto mode = form.effective();
    bool valid = !form.input.empty() && !form.output.empty() && mode != Mode::Auto &&
        (mode != Mode::Text || !form.main.family.empty() || !form.main.path.empty());
    if (mode == Mode::Comic && form.comic.resize && form.comic.width * form.comic.height > 64*1024*1024)
        valid = false;
    ImGui::BeginDisabled(busy() || !valid);
    if (ImGui::Button(tr("Convert", "开始转换"), {ImGui::GetFontSize() * 7, 0})) {
        std::error_code ec;
        auto dest = fs::u8path(form.output);
        if (fs::equivalent(fs::u8path(form.input), dest, ec) && !ec) error = tr("Choose a different output.", "请选择不同的输出路径。");
        else if (fs::exists(dest, ec)) ImGui::OpenPopup("Replace output?");
        else launch();
    }
    ImGui::EndDisabled();
    if (mode != Mode::Print && mode != Mode::Auto) {
        ImGui::SameLine();
        ImGui::Checkbox(tr("Live preview", "实时预览"), &preview.enabled);
        const std::string samplePdf = bundledSample(mode);
        if (preview.enabled && (mode == Mode::Comic || (mode == Mode::Raster && !samplePdf.empty()))) {
            int fallback = mode == Mode::Comic
                ? (form.comic.spread ? 3 : form.comic.split ? 5 : 4)
                : (form.pdf.columns ? 23 : 7);
            int pages = preview.page.pages > 0 ? preview.page.pages : fallback;
            preview.index = std::clamp(preview.index, 0, pages - 1);
            ImGui::SameLine();
            ImGui::BeginDisabled(preview.index == 0);
            if (ImGui::SmallButton("<")) --preview.index;
            ImGui::EndDisabled();
            ImGui::SameLine();
            ImGui::Text("%d / %d", preview.index + 1, pages);
            ImGui::SameLine();
            ImGui::BeginDisabled(preview.index >= pages - 1);
            if (ImGui::SmallButton(">")) ++preview.index;
            ImGui::EndDisabled();
        }
    }
    if (ImGui::BeginPopupModal("Replace output?", nullptr, ImGuiWindowFlags_AlwaysAutoResize)) {
        ImGui::TextWrapped("%s", tr("Replace the existing file when conversion succeeds?", "转换成功后替换已有文件？"));
        if (ImGui::Button(tr("Replace", "替换"))) { launch(); ImGui::CloseCurrentPopup(); }
        ImGui::SameLine();
        if (ImGui::Button(tr("Keep file", "保留原文件"))) ImGui::CloseCurrentPopup();
        ImGui::EndPopup();
    }
    if (busy() && !inspectFonts) {
        ImGui::SameLine();
        ImGui::BeginDisabled(stop.load());
        if (ImGui::Button(stop ? tr("Cancelling...", "正在取消...") : tr("Cancel", "取消"))) stop = true;
        ImGui::EndDisabled();
    }
    if (!error.empty()) ImGui::TextWrapped("%s", error.c_str());
    if (hasTask) {
        if (!busy() && !progress.code && !saved.empty()) {
            ImGui::SameLine();
            if (ImGui::Button(tr("Open output", "打开输出"))) openDocument(saved);
        }
        std::lock_guard lock(mutex);
        auto caption = progress.stage + "  " + std::to_string(progress.percent) + "%";
        if (!busy() && progress.code) caption = progress.stage + " (exit " + std::to_string(progress.code) + ")";
        ImGui::ProgressBar(progress.percent * .01f, {-1, 0}, caption.c_str());
        if (ImGui::CollapsingHeader("Log", ImGuiTreeNodeFlags_DefaultOpen)) {
            ImGui::BeginChild("messages", {0, ImGui::GetFontSize() * 8}, ImGuiChildFlags_Border,
                              ImGuiWindowFlags_HorizontalScrollbar);
            bool follow = ImGui::GetScrollY() >= ImGui::GetScrollMaxY();
            for (auto& line : log) ImGui::TextUnformatted(line.c_str());
            if (follow) ImGui::SetScrollHereY();
            ImGui::EndChild();
        }
    }
    preview.draw(form);
}

void App::draw(std::string dropped) {
    setUiLang(form.language == "en" ? UiLang::En : UiLang::Zh);
    tick();
    if (!dropped.empty() && !busy()) {
        std::error_code ec;
        if (fs::is_directory(fs::u8path(dropped), ec)) form.mode = Mode::Print;
        else if (form.mode == Mode::Print) form.mode = Mode::Text;
        select(std::move(dropped));
        goToConvert = true;
    }
    ImGui::SetNextWindowPos({0,0});
    ImGui::SetNextWindowSize(ImGui::GetIO().DisplaySize);
    ImGui::Begin("DocuCraft", nullptr, ImGuiWindowFlags_NoDecoration | ImGuiWindowFlags_NoMove |
                                      ImGuiWindowFlags_NoSavedSettings);
    const float topY = ImGui::GetCursorPosY();
    const float leftX = ImGui::GetCursorPosX();
    const float langWidth = ImGui::GetFontSize() * 5.6f;
    const float scaleWidth = ImGui::GetFontSize() * 5;
    const float headerEnd = leftX + ImGui::GetContentRegionAvail().x;
    const char* scaleLabel = tr("UI scale", "界面缩放");
    const char* langLabel = tr("Language", "语言");
    const float gap = ImGui::GetStyle().ItemSpacing.x;
    const float scaleStart = headerEnd - scaleWidth - ImGui::CalcTextSize(scaleLabel).x
                             - ImGui::GetStyle().ItemInnerSpacing.x;
    const float langStart = scaleStart - gap - langWidth - ImGui::CalcTextSize(langLabel).x
                            - ImGui::GetStyle().ItemInnerSpacing.x;
    // Draw right-aligned header controls on the same row as the tab bar.
    ImGui::SetCursorPos({langStart, topY});
    ImGui::SetNextItemWidth(langWidth);
    const char* curLang = form.language == "en" ? "English" : "中文";
    if (ImGui::BeginCombo(langLabel, curLang)) {
        if (ImGui::Selectable("中文", form.language != "en")) {
            form.language = "zh";
            setUiLang(UiLang::Zh);
        }
        if (ImGui::Selectable("English", form.language == "en")) {
            form.language = "en";
            setUiLang(UiLang::En);
        }
        ImGui::EndCombo();
    }
    ImGui::SameLine(scaleStart);
    ImGui::SetNextItemWidth(scaleWidth);
    auto percent = [](int n) { return std::to_string(n) + "%"; };
    if (ImGui::BeginCombo(scaleLabel, percent(form.uiScalePercent).c_str())) {
        for (int value : {75, 85, 90, 100, 110, 125, 150}) {
            const bool active = form.uiScalePercent == value;
            if (ImGui::Selectable(percent(value).c_str(), active)) form.uiScalePercent = value;
            if (active) ImGui::SetItemDefaultFocus();
        }
        ImGui::EndCombo();
    }
    ImGui::SetCursorPos({leftX, topY});
    if (ImGui::BeginTabBar("tools")) {
        if (ImGui::BeginTabItem(tr("Conversion", "转换"), nullptr, goToConvert ? ImGuiTabItemFlags_SetSelected : 0)) {
            goToConvert = false;
            auto available = ImGui::GetContentRegionAvail();
            bool wide = available.x > ImGui::GetFontSize() * 49;
            ImGui::BeginChild("controls", {wide ? available.x * .40f : 0, wide ? 0 : available.y * .45f},
                              ImGuiChildFlags_Border);
            drawConversion(*this);
            companion.sender(form.output, busy());
            ImGui::EndChild();
            if (wide) ImGui::SameLine();
            ImGui::BeginChild("result", {}, ImGuiChildFlags_Border);
            progressPanel();
            ImGui::EndChild();
            ImGui::EndTabItem();
        }
        if (ImGui::BeginTabItem(tr("Companion", "无线传书"))) {
            ImGui::BeginChild("remote");
            companion.draw(form);
            ImGui::EndChild();
            ImGui::EndTabItem();
        }
        ImGui::EndTabBar();
    }
    ImGui::End();
}
}
