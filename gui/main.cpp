#include "ui_main.h"
#include "win32_platform.h"
#include <windows.h>
#include <shellapi.h>
#include <objbase.h>

using namespace desktop;

int WINAPI WinMain(HINSTANCE, HINSTANCE, LPSTR, int) {
    if (FAILED(CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED))) return 1;
    int result = 0;
    try {
        int argc;
        auto args = CommandLineToArgvW(GetCommandLineW(), &argc);
        const std::wstring option = args && argc == 2 ? args[1] : L"";
        if (args) LocalFree(args);
        if (option == L"--setup-firewall" || option == L"--setup-firewall-fallback") {
            int port = option == L"--setup-firewall" ? companionPort : fallbackTcpPort;
            result = installFirewall(port) ? 0 : 1;
        } else {
            Settings settings(dataFolder());
            trace("Starting desktop");
            App app(settings);
            runWindow(app.form.uiScalePercent, [&](std::string drop) { app.draw(std::move(drop)); });
            trace("Shutting down");
        }
    } catch (const std::exception& e) {
        MessageBoxA(nullptr, e.what(), "DocuCraft", MB_ICONERROR);
        result = 1;
    }
    CoUninitialize();
    return result;
}
