#pragma once

#include <mupdf/fitz.h>
#include <mutex>

namespace docucraft {
inline fz_locks_context* shapingLocks() {
    static std::mutex locks[FZ_LOCK_MAX];
    static fz_locks_context callbacks{
        nullptr,
        [](void*, int n) { locks[n].lock(); },
        [](void*, int n) { locks[n].unlock(); }
    };
    return &callbacks;
}
}
