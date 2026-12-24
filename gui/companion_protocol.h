#pragma once

#include "cli_runner.h"
#include <chrono>
#include <condition_variable>
#include <deque>
#include <set>

namespace desktop {
inline constexpr int companionPort = 53421;
inline constexpr int fallbackTcpPort = 43421;
inline constexpr char discovery[] = "HARDCOPY_DISCOVER_V1";

struct Request {
    std::string method, path;
    std::map<std::string, std::string> headers;
    uint64_t length;
    std::string header(const std::string& key) const;
};
bool parseHeaders(const std::string& head, Request& req);

struct Reply {
    int status;
    json body;
    fs::path file{};
};
using Reader = std::function<size_t(char*, size_t)>;

struct JobView {
    std::string id, fileName, batchId, type, message;
    int batchIndex = 0, batchCount = 0;
    std::string status = "queued", stage = "queued";
    int progress = 0;
    uint64_t received = 0, bytes = 0;
    bool cancelled = false;
    bool finished() const { return status == "completed" || status == "failed"; }
    json details() const;
};

class CompanionProtocol {
public:
    CompanionProtocol(Settings&, std::string name, fs::path inbox, std::string fallback);
    json info() const;
    void enablePairing();
    Reply handle(const Request&, const Reader&);
    void setOverride(std::optional<Form>);
    void cancel(const std::string& id, bool batch = false, bool remote = false);
    std::vector<JobView> views() const;
    std::deque<std::string> recent() const;
    int active() const;
    bool processNext(const Runner&);
    void stop();
private:
    friend class CompanionServer;
    void setTcpPort(int port);
    int tcpPort_ = companionPort;
    struct Job : JobView {
        json options;
        fs::path directory, input, output;
        Assets assets;
        Cancel stop{false};
        bool busy = false;
    };
    Settings& settings_;
    std::string name_;
    fs::path inbox_;
    std::string fallback_;
    mutable std::mutex mutex_;
    std::condition_variable ready_;
    std::chrono::steady_clock::time_point pairing_;
    std::map<std::string, std::shared_ptr<Job>> jobs_;
    std::deque<std::shared_ptr<Job>> queue_;
    std::deque<std::string> order_, recent_;
    std::set<std::string> blocked_;
    std::optional<Form> pc_;
    int slots_ = 0, active_ = 0;
    bool stopping_ = false;

    void note(std::string);
    Reply create(const json& spec);
    Reply upload(Job&, const std::string& slot, const Request&, const Reader&);
    void receive(Job&);
    void convert(Job&, const Runner&, const Args&);
    void cleanup(Job&);
};
}
