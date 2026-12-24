#ifndef DOCUCRAFT_LAYOUT_EPUB_WEBP_H_
#define DOCUCRAFT_LAYOUT_EPUB_WEBP_H_

#include <filesystem>

extern "C" {
#include <mupdf/fitz.h>
}

namespace docucraft {

struct Logger;

#if DOCUCRAFT_HAS_EPUB_WEBP
fz_document* openMupdfDocument(fz_context* ctx, const std::filesystem::path& path, Logger* log);
#else
inline fz_document* openMupdfDocument(fz_context* ctx, const std::filesystem::path& path, Logger*) {
    return fz_open_document(ctx, path.string().c_str());
}
#endif

}

#endif
