#include "cli_runner.h"
#include <windows.h>
#include <shellapi.h>
#include <iostream>

using namespace desktop;

static int child(int count, wchar_t** args) {
    if (count == 3 && std::wstring(args[1]) == L"--list-fonts" && std::wstring(args[2]) == L"宋体")
        return 0;
    if (count != 6 || std::wstring(args[2]) != L"测试 directory\\" ||
        std::wstring(args[3]) != L"内\"文" || std::wstring(args[4]) != L"--cancel-event")
        return 6;
    if (std::wstring(args[1]) == L"--fail") {
        std::cerr << "[cli] done 100%\nerror detail";
        return 7;
    }
    HANDLE event = OpenEventW(SYNCHRONIZE, FALSE, args[5]);
    if (!event) return 5;
    std::cerr << "[gui] ocr 38%\n";
    auto result = WaitForSingleObject(event, 5000);
    CloseHandle(event);
    return result == WAIT_OBJECT_0 ? 8 : 4;
}

int main() {
    int argc = 0;
    auto argv = CommandLineToArgvW(GetCommandLineW(), &argc);
    if (!argv) return 2;
    if (argc > 1) return child(argc, argv);
    LocalFree(argv);

    Progress progress;
    Cancel cancelled{false};
    auto exe = executable();
    Args args{{"--fail", "测试 directory\\", "内\"文"}};
    std::string tail;
    auto log = [&](const std::string& line) {
        if (!progress.parse(line)) tail = line;
        if (progress.stage == "ocr") cancelled = true;
    };
    int code = runProcess(exe, args, cancelled, log);
    if (code != 7 || tail != "error detail" || progress.stage != "done") return 10;
    progress.finish(code);
    if (progress.stage != "failed") return 11;
    if (runProcess(exe, {{"--list-fonts", "宋体"}}, cancelled, log)) return 12;
    args.values[0] = "--print";
    code = runProcess(exe, args, cancelled, log);
    if (code != 8 || !cancelled || progress.percent != 38) return 13;
    std::cout << "GUI process tests passed\n";
}
