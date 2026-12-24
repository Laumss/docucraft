#pragma once

#ifdef DOCUCRAFT_HB_MUPDF
namespace docucraft {
void hbMupdfLock();
void hbMupdfUnlock();
}
#endif

namespace docucraft {

struct HbGuard {
    HbGuard() {
#ifdef DOCUCRAFT_HB_MUPDF
        hbMupdfLock();
#endif
    }
    ~HbGuard() {
#ifdef DOCUCRAFT_HB_MUPDF
        hbMupdfUnlock();
#endif
    }
    HbGuard(const HbGuard&) = delete;
    HbGuard& operator=(const HbGuard&) = delete;
};

}
