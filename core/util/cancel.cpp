#include "util/cancel.h"

namespace docucraft {
namespace {
thread_local CancelRegistry::Token active;
}

CancelRegistry& CancelRegistry::instance() {
    static CancelRegistry registry;
    return registry;
}

CancelRegistry::Token CancelRegistry::acquire(const char* id) {
    if (!id) return {};
    std::lock_guard<std::mutex> guard(mutex_);
    auto& token = jobs_[id];
    if (!token) token = std::make_shared<Job>(id);
    return token;
}

void CancelRegistry::release(const Token& token) {
    if (!token) return;
    std::lock_guard<std::mutex> guard(mutex_);
    jobs_.erase(token->id);
}

void CancelRegistry::cancel(const char* id) {
    // A request just before the top-level call starts must also take effect.
    if (auto token = acquire(id)) token->cancelled = true;
}

bool CancelRegistry::cancelled(const char* id) {
    if (!id) return false;
    if (active && active->id == id) return active->cancelled;
    std::lock_guard<std::mutex> guard(mutex_);
    const auto it = jobs_.find(id);
    return it != jobs_.end() && it->second->cancelled;
}

CancelScope::CancelScope(const char* id)
    : CancelScope(CancelRegistry::instance().acquire(id)) {
    owner_ = previous_ != active;
}

CancelScope::CancelScope(CancelRegistry::Token token) : previous_(std::move(active)) {
    active = std::move(token);
}

CancelScope::~CancelScope() {
    if (owner_) CancelRegistry::instance().release(active);
    active = std::move(previous_);
}

CancelRegistry::Token CancelScope::current() { return active; }
bool currentJobCancelled() { return active && active->cancelled; }
bool jobCancelled(const char* id) { return CancelRegistry::instance().cancelled(id); }

}  // namespace docucraft
