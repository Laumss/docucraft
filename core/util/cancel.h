#pragma once

#include <atomic>
#include <map>
#include <memory>
#include <mutex>
#include <string>

namespace docucraft {

class CancelRegistry {
public:
    struct Job {
        explicit Job(std::string name) : id(std::move(name)) {}
        const std::string id;
        std::atomic<bool> cancelled{false};
    };
    using Token = std::shared_ptr<Job>;

    static CancelRegistry& instance();
    void cancel(const char* id);
    bool cancelled(const char* id);

private:
    friend class CancelScope;
    Token acquire(const char* id);
    void release(const Token& token);

    std::mutex mutex_;
    std::map<std::string, Token> jobs_;
};

class CancelScope {
public:
    explicit CancelScope(const char* id);
    explicit CancelScope(CancelRegistry::Token token);
    ~CancelScope();
    CancelScope(const CancelScope&) = delete;
    CancelScope& operator=(const CancelScope&) = delete;
    static CancelRegistry::Token current();

private:
    CancelRegistry::Token previous_;
    bool owner_ = false;
};

bool jobCancelled(const char* jobId);
bool currentJobCancelled();

}
