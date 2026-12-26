#include "cli_runner.h"
#include <algorithm>
#include <charconv>
#include <string_view>
#ifdef _WIN32
#include <windows.h>
#endif

namespace desktop {
bool Progress::parse(const std::string& log) {
    static constexpr std::string_view stages[] = {"parse","layout","render","package","done","ocr"};
    std::string_view line(log);
    if (!line.empty() && line.back() == '\r') line.remove_suffix(1);
    auto number = [](std::string_view value, int& n) {
        auto end = value.data() + value.size();
        auto r = std::from_chars(value.data(), end, n);
        return r.ec == std::errc{} && r.ptr == end && n >= 0;
    };
    std::string_view name;
    if (line.substr(0, 15) == "PROGRESS stage=") {
        line.remove_prefix(15);
        auto split = line.find(" percent=");
        int index = 0;
        if (split == line.npos || !number(line.substr(0, split), index) ||
            index >= int(std::size(stages))) return false;
        name = stages[index];
        line.remove_prefix(split + 9);
    } else {
        auto id = line.find("] ");
        if (id == line.npos || id <= 1 || line.front() != '[' || line.back() != '%') return false;
        line.remove_prefix(id + 2);
        auto space = line.find(' ');
        if (space == line.npos) return false;
        name = line.substr(0, space);
        if (std::find(std::begin(stages), std::end(stages), name) == std::end(stages)) return false;
        line.remove_prefix(space + 1);
        line.remove_suffix(1);
    }
    int value = 0;
    if (!number(line, value) || value > 100) return false;
    percent = value;
    stage = name;
    return true;
}

void Progress::finish(int exitCode) {
    code = exitCode;
    stage = code == 0 ? "done" : code == 8 ? "cancelled" : "failed";
    if (code == 0) percent = 100;
}

// A run of backslashes doubles only before a quote, including the closing quote.
std::wstring quoteArg(const std::wstring& arg) {
    std::wstring result = L"\"";
    size_t slashes = 0;
    for (wchar_t c : arg) {
        if (c == L'\\') {
            ++slashes;
            continue;
        }
        result.append(c == L'"' ? slashes * 2 + 1 : slashes, L'\\');
        result += c;
        slashes = 0;
    }
    result.append(slashes * 2, L'\\');
    return result + L'"';
}

#ifdef _WIN32
fs::path executable() {
    std::wstring path(32768, 0);
    auto len = GetModuleFileNameW(nullptr, path.data(), DWORD(path.size()));
    if (!len || len == path.size()) throw std::runtime_error("Cannot locate executable");
    return path.substr(0, len);
}

namespace {
struct Handle {
    HANDLE value = nullptr;
    ~Handle() { if (value && value != INVALID_HANDLE_VALUE) CloseHandle(value); }
};

class Child {
    Handle read_, process_;
    std::string pending_;
    bool drain(const Log& log) {
        DWORD available = 0;
        if (!PeekNamedPipe(read_.value, nullptr, 0, nullptr, &available, nullptr) || !available)
            return false;
        DWORD bytes = 0;
        char buf[8192];
        if (!ReadFile(read_.value, buf, std::min<DWORD>(available, sizeof buf), &bytes, nullptr) ||
            !bytes) return false;
        pending_.append(buf, bytes);
        size_t start = 0;
        while (true) {
            auto next = pending_.find('\n', start);
            if (next == std::string::npos) break;
            auto end = next > start && pending_[next - 1] == '\r' ? next - 1 : next;
            if (end > start) log(pending_.substr(start, end - start));
            start = next + 1;
        }
        pending_.erase(0, start);
        if (pending_.size() > 65536) {
            log(pending_);
            pending_.clear();
        }
        return true;
    }

public:
    bool start(const fs::path& exe, std::wstring& command) {
        SECURITY_ATTRIBUTES attr{sizeof(attr), nullptr, TRUE};
        Handle writer;
        if (!CreatePipe(&read_.value, &writer.value, &attr, 0) ||
            !SetHandleInformation(read_.value, HANDLE_FLAG_INHERIT, 0)) return false;
        Handle input{CreateFileW(L"NUL", GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE,
                                 &attr, OPEN_EXISTING, 0, nullptr)};
        if (input.value == INVALID_HANDLE_VALUE) return false;

        // Only this child's endpoints may cross the process boundary. Jobs can
        // start concurrently while Companion sockets and other pipes are live.
        STARTUPINFOEXW startup{};
        startup.StartupInfo.cb = sizeof(startup);
        startup.StartupInfo.dwFlags = STARTF_USESTDHANDLES;
        startup.StartupInfo.hStdInput = input.value;
        startup.StartupInfo.hStdOutput = startup.StartupInfo.hStdError = writer.value;
        SIZE_T size = 0;
        InitializeProcThreadAttributeList(nullptr, 1, 0, &size);
        std::vector<unsigned char> storage(size);
        auto& attributes = startup.lpAttributeList;
        attributes = reinterpret_cast<LPPROC_THREAD_ATTRIBUTE_LIST>(storage.data());
        if (!size || !InitializeProcThreadAttributeList(attributes, 1, 0, &size)) return false;
        HANDLE handles[]{writer.value, input.value};
        PROCESS_INFORMATION process{};
        bool ok = UpdateProcThreadAttribute(attributes, 0, PROC_THREAD_ATTRIBUTE_HANDLE_LIST,
                       handles, sizeof(handles), nullptr, nullptr) &&
                  CreateProcessW(exe.c_str(), command.data(), nullptr, nullptr, TRUE,
                       CREATE_NO_WINDOW | EXTENDED_STARTUPINFO_PRESENT, nullptr, nullptr,
                       &startup.StartupInfo, &process);
        DeleteProcThreadAttributeList(attributes);
        if (!ok) return false;
        CloseHandle(process.hThread);
        process_.value = process.hProcess;
        return true;
    }

    int wait(HANDLE event, const Cancel& cancel, const Log& log) {
        bool signalled = false;
        for (;;) {
            if (event && !signalled && cancel.load()) signalled = SetEvent(event);
            auto result = WaitForSingleObject(process_.value, drain(log) ? 0 : 20);
            if (result == WAIT_OBJECT_0) break;
            if (result == WAIT_FAILED) return -1;
        }
        while (drain(log)) {}
        if (!pending_.empty()) log(pending_);
        DWORD code;
        if (!GetExitCodeProcess(process_.value, &code)) return -1;
        return static_cast<int>(code);
    }
};
}

int runProcess(const fs::path& exe, const Args& args, const Cancel& cancel, const Log& log) {
    if (cancel) return 8;
    auto cmd = quoteArg(exe.wstring());
    for (auto& arg : args.values) cmd += L" " + quoteArg(fs::u8path(arg).wstring());
    Handle event;
    if (args.values.empty() || args.values.front() != "--list-fonts") {
        auto name = L"Local\\DocuCraft-" + fs::u8path(randomHex(16)).wstring();
        event.value = CreateEventW(nullptr, TRUE, FALSE, name.c_str());
        if (!event.value || GetLastError() == ERROR_ALREADY_EXISTS) {
            log("Cannot create cancellation event");
            return -1;
        }
        cmd += L" --cancel-event " + quoteArg(name);
    }
    Child child;
    if (!child.start(exe, cmd)) {
        log("Cannot start CLI (Windows error " + std::to_string(GetLastError()) + ")");
        return -1;
    }
    return child.wait(event.value, cancel, log);
}

int runCli(const Args& args, const Cancel& cancel, const Log& log) {
    auto folder = executable().parent_path();
    auto cli = folder / "docucraft-cli.exe";
    if (!fs::is_regular_file(cli)) cli = folder.parent_path() / "cli" / "docucraft-cli.exe";
    return runProcess(cli, args, cancel, log);
}
#endif
}
