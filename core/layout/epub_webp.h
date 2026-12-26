#ifndef DOCUCRAFT_LAYOUT_EPUB_WEBP_H_
#define DOCUCRAFT_LAYOUT_EPUB_WEBP_H_

#include <filesystem>

extern "C" {
#include <mupdf/fitz.h>
}

namespace docucraft {

struct Logger;

// Opens a document with MuPDF. Two kinds of EPUB are opened from an in-memory
// copy instead of the file:
// - WebP pictures, which MuPDF cannot decode and would drop. They are
//   re-encoded under the same names (opaque: gray JPEG; with alpha: gray +
//   alpha PNG). Pages render in gray, so the colour is not needed.
// - Popup footnotes, which MuPDF would lay out wherever the book keeps them.
//   See parser/epub_footnotes.h.
// Other files go straight to fz_open_document. Throws like fz_open_document.
#if DOCUCRAFT_HAS_EPUB_WEBP
fz_document* openMupdfDocument(fz_context* ctx, const std::filesystem::path& path, Logger* log);
#else
inline fz_document* openMupdfDocument(fz_context* ctx, const std::filesystem::path& path, Logger*) {
    return fz_open_document(ctx, path.string().c_str());
}
#endif

}  // namespace docucraft

#endif  // DOCUCRAFT_LAYOUT_EPUB_WEBP_H_
