#include "win32_platform.h"
#include <windows.h>
#include <commdlg.h>
#include <shellapi.h>
#include <shlobj.h>
#include <GL/gl.h>
#include <imgui.h>
#include <imgui_impl_win32.h>
#include <imgui_impl_opengl3.h>
#include <algorithm>
#include <fstream>
#include <utility>

extern IMGUI_IMPL_API LRESULT ImGui_ImplWin32_WndProcHandler(HWND, UINT, WPARAM, LPARAM);

namespace desktop {
namespace {
HWND window;
NOTIFYICONDATAW tray{};
constexpr UINT trayClick = WM_APP + 17;
bool trayVisible = false, dpiChanged = false;
std::string dropped;
UINT shellRestart;

fs::path folder(int id) {
    wchar_t buffer[MAX_PATH];
    if (FAILED(SHGetFolderPathW(nullptr, id, nullptr, SHGFP_TYPE_CURRENT, buffer))) return {};
    return buffer;
}

void addTray() {
    tray.cbSize = sizeof(tray);
    tray.uID = 1;
    tray.hWnd = window;
    tray.uFlags = NIF_MESSAGE | NIF_ICON | NIF_TIP;
    tray.uCallbackMessage = trayClick;
    tray.hIcon = LoadIconW(nullptr, MAKEINTRESOURCEW(32512));
    wcscpy(tray.szTip, L"DocuCraft");
    trayVisible = Shell_NotifyIconW(NIM_ADD, &tray);
}

void restore(HWND hwnd) {
    ShowWindow(hwnd, SW_RESTORE);
    SetForegroundWindow(hwnd);
}

LRESULT CALLBACK messages(HWND hwnd, UINT event, WPARAM first, LPARAM second) {
    switch (event) {
        case WM_CLOSE:
            PostQuitMessage(0);
            return 0;
        case WM_DESTROY:
            PostQuitMessage(0);
            return 0;
        case WM_DPICHANGED: {
            auto rect = reinterpret_cast<const RECT*>(second);
            SetWindowPos(hwnd, nullptr, rect->left, rect->top, rect->right - rect->left,
                         rect->bottom - rect->top, SWP_NOZORDER | SWP_NOACTIVATE);
            dpiChanged = true;
            return 0;
        }
        case WM_DROPFILES: {
            auto handle = reinterpret_cast<HDROP>(first);
            UINT size = DragQueryFileW(handle, 0, nullptr, 0);
            std::wstring file(size + 1, 0);
            if (DragQueryFileW(handle, 0, file.data(), size + 1))
                dropped = fs::path(file.c_str()).u8string();
            DragFinish(handle);
            restore(hwnd);
            return 0;
        }
        case trayClick:
            if (second == WM_LBUTTONUP || second == WM_LBUTTONDBLCLK) restore(hwnd);
            if (second == WM_RBUTTONUP) {
                HMENU menu = CreatePopupMenu();
                AppendMenuW(menu, MF_STRING, 1, L"Open DocuCraft");
                AppendMenuW(menu, MF_STRING, 2, L"Exit");
                POINT p;
                GetCursorPos(&p);
                SetForegroundWindow(hwnd);
                int id = TrackPopupMenu(menu, TPM_RETURNCMD | TPM_RIGHTBUTTON,
                                        p.x, p.y, 0, hwnd, nullptr);
                DestroyMenu(menu);
                if (id == 1) restore(hwnd);
                if (id == 2) PostQuitMessage(0);
            }
            return 0;
    }
    if (ImGui_ImplWin32_WndProcHandler(hwnd, event, first, second)) return 1;
    return DefWindowProcW(hwnd, event, first, second);
}

void updateScale(int percent) {
    dpiChanged = false;
    float scale = ImGui_ImplWin32_GetDpiScaleForHwnd(window);
    if (!(scale >= 0.75f && scale <= 4.f)) scale = 1;
    scale *= percent / 100.f;
    auto& style = ImGui::GetStyle();
    style = ImGuiStyle();
    ImGui::StyleColorsLight();
    style.FrameRounding = style.GrabRounding = 4;
    style.WindowPadding = {16, 12};
    style.FramePadding = {7, 5};
    style.ItemSpacing = {9, 7};
    style.Colors[ImGuiCol_WindowBg] = {.976f,.980f,.985f,1};
    style.Colors[ImGuiCol_Text] = {.095f,.16f,.24f,1};
    style.Colors[ImGuiCol_TextDisabled] = {.32f,.39f,.45f,1};
    style.Colors[ImGuiCol_PlotHistogram] = {.21f,.63f,.54f,1};
    style.ScaleAllSizes(scale);
    auto fonts = ImGui::GetIO().Fonts;
    // The backend only uploads the atlas automatically on its first frame.
    const bool reloading = fonts->TexID != nullptr;
    if (reloading) ImGui_ImplOpenGL3_DestroyFontsTexture();
    fonts->Clear();
    auto path = windowsFont();
    if (!path.empty())
        fonts->AddFontFromFileTTF(path.c_str(), 17 * scale, nullptr,
                                  fonts->GetGlyphRangesChineseFull());
    if (!fonts->Fonts.Size) {
        ImFontConfig config;
        config.SizePixels = 16 * scale;
        fonts->AddFontDefault(&config);
    }
    if (reloading) ImGui_ImplOpenGL3_CreateFontsTexture();
}

struct Window {
    HDC dc = nullptr;
    HGLRC context = nullptr;
    bool backend = false, renderer = false;
    ~Window() {
        if (trayVisible) Shell_NotifyIconW(NIM_DELETE, &tray);
        if (renderer) ImGui_ImplOpenGL3_Shutdown();
        if (backend) ImGui_ImplWin32_Shutdown();
        if (ImGui::GetCurrentContext()) ImGui::DestroyContext();
        wglMakeCurrent(nullptr, nullptr);
        if (context) wglDeleteContext(context);
        if (dc) ReleaseDC(window, dc);
        if (window) DestroyWindow(window);
    }
    void init() {
        // docucraft.manifest sets process-wide PerMonitorV2 before OpenGL starts.
        WNDCLASSW cls{};
        cls.lpfnWndProc = messages;
        cls.lpszClassName = L"DocuCraft";
        cls.hInstance = GetModuleHandleW(nullptr);
        cls.hCursor = LoadCursorW(nullptr, MAKEINTRESOURCEW(32512));
        cls.hIcon = LoadIconW(nullptr, MAKEINTRESOURCEW(32512));
        cls.style = CS_OWNDC;
        if (!RegisterClassW(&cls)) throw std::runtime_error("Cannot register window");
        auto scale = ImGui_ImplWin32_GetDpiScaleForMonitor(
            MonitorFromPoint({0,0}, MONITOR_DEFAULTTOPRIMARY));
        RECT area{};
        SystemParametersInfoW(SPI_GETWORKAREA, 0, &area, 0);
        int width = std::min<int>(int(1080 * scale), area.right - area.left);
        int height = std::min<int>(int(850 * scale), area.bottom - area.top);
        window = CreateWindowW(cls.lpszClassName, L"DocuCraft", WS_OVERLAPPEDWINDOW,
             area.left + (area.right - area.left - width) / 2, area.top + (area.bottom - area.top - height) / 2,
             width, height, nullptr, nullptr, cls.hInstance, nullptr);
        if (!window) throw std::runtime_error("Cannot create window");
        dc = GetDC(window);
        PIXELFORMATDESCRIPTOR fmt{};
        fmt.nSize = sizeof(fmt);
        fmt.nVersion = 1;
        fmt.dwFlags = PFD_SUPPORT_OPENGL | PFD_DRAW_TO_WINDOW | PFD_DOUBLEBUFFER;
        fmt.iPixelType = PFD_TYPE_RGBA;
        fmt.cColorBits = 32;
        auto pixel = ChoosePixelFormat(dc, &fmt);
        if (!pixel || !SetPixelFormat(dc, pixel, &fmt) || !(context = wglCreateContext(dc)) ||
            !wglMakeCurrent(dc, context)) throw std::runtime_error("Cannot create OpenGL context");
        IMGUI_CHECKVERSION();
        ImGui::CreateContext();
        ImGui::GetIO().IniFilename = nullptr;
        ImGui::GetIO().ConfigFlags |= ImGuiConfigFlags_NavEnableKeyboard;
        backend = ImGui_ImplWin32_InitForOpenGL(window);
        renderer = ImGui_ImplOpenGL3_Init();
        if (!backend || !renderer) throw std::runtime_error("Cannot initialize ImGui");
        DragAcceptFiles(window, TRUE);
        ShowWindow(window, SW_SHOW);
    }
};
}

std::string computerName() {
    wchar_t name[MAX_COMPUTERNAME_LENGTH + 1];
    DWORD n = std::size(name);
    return GetComputerNameW(name, &n) ? fs::path(name).u8string() : "PC";
}

fs::path dataFolder() {
    auto root = folder(CSIDL_LOCAL_APPDATA);
    if (auto value = _wgetenv(L"LOCALAPPDATA"); value && *value) root = value;
    if (root.empty()) throw std::runtime_error("Local application data folder unavailable");
    return root / "DocuCraft";
}

fs::path inboxFolder() {
    auto root = folder(CSIDL_PROFILE);
    return root.empty() ? dataFolder() / "Inbox" : root / "Downloads" / "DocuCraft";
}

std::string windowsFont() {
    auto dir = folder(CSIDL_FONTS);
    if (dir.empty()) return {};
    for (auto name : {"msyh.ttc", "simhei.ttf", "simsun.ttc", "simsun.ttf"}) {
        std::error_code ec;
        if (fs::is_regular_file(dir / name, ec)) return (dir / name).u8string();
    }
    return {};
}

std::string browse(Dialog type) {
    if (type == Dialog::Folder) {
        BROWSEINFOW dialog{};
        dialog.hwndOwner = window;
        dialog.lpszTitle = L"Choose a folder of page images";
        dialog.ulFlags = BIF_RETURNONLYFSDIRS | BIF_NEWDIALOGSTYLE;
        auto item = SHBrowseForFolderW(&dialog);
        if (!item) return {};
        wchar_t path[MAX_PATH]{};
        bool ok = SHGetPathFromIDListW(item, path);
        CoTaskMemFree(item);
        return ok ? fs::path(path).u8string() : std::string{};
    }
    std::wstring file(32768, 0);
    OPENFILENAMEW dialog{};
    dialog.lStructSize = sizeof dialog;
    dialog.hwndOwner = window;
    dialog.lpstrFile = file.data();
    dialog.nMaxFile = DWORD(file.size());
    dialog.Flags = OFN_EXPLORER | OFN_NOCHANGEDIR | OFN_PATHMUSTEXIST;
    bool save = type == Dialog::SavePdf || type == Dialog::SaveComic;
    dialog.Flags |= save ? OFN_OVERWRITEPROMPT : OFN_FILEMUSTEXIST;
    switch (type) {
        case Dialog::Font: dialog.lpstrFilter = L"Fonts\0*.ttf;*.otf;*.ttc;*.otc\0"; break;
        case Dialog::Background: dialog.lpstrFilter = L"Images\0*.jpg;*.jpeg;*.png;*.bmp;*.webp\0"; break;
        case Dialog::SavePdf:
            dialog.lpstrFilter = L"PDF\0*.pdf\0";
            dialog.lpstrDefExt = L"pdf";
            break;
        case Dialog::SaveComic:
            dialog.lpstrFilter = L"CBZ\0*.cbz\0";
            dialog.lpstrDefExt = L"cbz";
            break;
        default:
            dialog.lpstrFilter =
                L"Documents and comics\0*.txt;*.md;*.markdown;*.pdf;*.epub;*.docx;*.mobi;*.prc;*.azw3;*.kf8;*.cbz;*.zip\0"
                L"Documents\0*.txt;*.md;*.markdown;*.pdf;*.epub;*.docx\0"
                L"E-books\0*.epub;*.mobi;*.prc;*.azw3;*.kf8\0Comics\0*.cbz;*.zip\0All files\0*.*\0";
    }
    bool ok = save ? GetSaveFileNameW(&dialog) : GetOpenFileNameW(&dialog);
    return ok ? fs::path(file.c_str()).u8string() : std::string{};
}

void openDocument(const std::string& value) {
    auto path = fs::u8path(value);
    if (extension(value) == ".pdf" || extension(value) == ".cbz")
        ShellExecuteW(window, L"open", path.c_str(), nullptr, nullptr, SW_SHOW);
}

void trace(const std::string& text) {
    static std::mutex mutex;
    std::lock_guard lock(mutex);
    static std::ofstream out(dataFolder() / "gui.log", std::ios::binary);
    out << GetTickCount64() << ' ' << text << '\n' << std::flush;
}

void runWindow(const int& uiScalePercent, const std::function<void(std::string)>& draw) {
    Window shell;
    shell.init();
    int appliedScale = 0;
    trace("Window ready");
    while (true) {
        MSG msg{};
        while (PeekMessageW(&msg, nullptr, 0, 0, PM_REMOVE)) {
            if (msg.message == WM_QUIT) return;
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
        if (!IsWindowVisible(window) || IsIconic(window)) {
            WaitMessage();
            continue;
        }
        if (dpiChanged || appliedScale != uiScalePercent) {
            appliedScale = uiScalePercent;
            updateScale(appliedScale);
        }
        ImGui_ImplOpenGL3_NewFrame();
        ImGui_ImplWin32_NewFrame();
        ImGui::NewFrame();
        draw(std::exchange(dropped, {}));
        ImGui::Render();
        auto display = ImGui::GetIO().DisplaySize;
        glViewport(0, 0, int(display.x), int(display.y));
        glClearColor(1, 1, 1, 1);
        glClear(GL_COLOR_BUFFER_BIT);
        ImGui_ImplOpenGL3_RenderDrawData(ImGui::GetDrawData());
        SwapBuffers(shell.dc);
        MsgWaitForMultipleObjects(0, nullptr, FALSE, 16, QS_ALLINPUT);
    }
}
}
