#pragma once

#include "app_state.h"
#include <atomic>
#include <functional>
#include <map>

namespace desktop {
using Cancel = std::atomic_bool;
using Log = std::function<void(const std::string&)>;
struct Args {
    std::vector<std::string> values;
    void flag(const std::string& key, bool enabled = true);
    void add(const std::string& key, const std::string& value);
    void add(const std::string& key, double value);
    bool has(const std::string& key) const;
    std::string get(const std::string& key) const;
};

struct Progress {
    std::string stage = "starting";
    int percent = 0, code = -1;
    bool parse(const std::string&);
    void finish(int exitCode);
};

using Assets = std::map<std::string, std::string>;
using Runner = std::function<int(const Args&, const Cancel&, const Log&)>;
Args convertArgs(const Form&, int width = 0, int height = 0);
Args previewArgs(const Form&, const std::string& path, int index = 0, const std::string& samplePdf = {});
Args phoneArgs(const std::string& input, const std::string& output, const json& options,
               const Assets&, const std::string& fallback, const std::optional<Form>& pc);

std::wstring quoteArg(const std::wstring& arg);
int runCli(const Args&, const Cancel&, const Log&);
#ifdef _WIN32
int runProcess(const fs::path& exe, const Args&, const Cancel&, const Log&);
fs::path executable();
#endif
}
