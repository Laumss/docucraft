// hb_glue.h — RAII guard for calling HarfBuzz when docucraft reuses MuPDF's
// bundled copy (DOCUCRAFT_HB_MUPDF, see hb_mupdf_prefix.h / cpp/CMakeLists.txt).
//
// MuPDF compiles its HarfBuzz with a custom allocator (hb_malloc_impl =
// fz_hb_malloc) that fetches an fz_context from a single global "secret" set
// by fz_hb_lock(ctx) and cleared by fz_hb_unlock(). ANY fzhb_* call that
// allocates or frees (hb_buffer_create, hb_shape, hb_ft_font_create_*, the
// matching destroys, …) therefore crashes unless an fz_hb_lock is in effect.
//
// Drop `docucraft::HbGuard guard;` at the top of any scope that calls hb_*.
// The guard is nestable (an inner guard is a no-op while an outer one is
// active). When DOCUCRAFT_HB_MUPDF is not set the guard compiles to nothing.
#pragma once

#ifdef DOCUCRAFT_HB_MUPDF
namespace docucraft {
void hbMupdfLock();
void hbMupdfUnlock();
}  // namespace docucraft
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

}  // namespace docucraft
