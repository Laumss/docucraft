#ifndef DOCUCRAFT_PARSER_PDF_COMIC_PARSER_H_
#define DOCUCRAFT_PARSER_PDF_COMIC_PARSER_H_

#include <filesystem>

#include "../comic.h"
#include "../logger.h"

namespace docucraft {

// Extract the embedded page images from a comic PDF into a ComicDocument,
// in reading (page) order. This is the comic counterpart to parsePdf():
// parsePdf reflows the text layer, whereas this pulls the raw image XObjects
// out so the comic → dither → CBZ path can consume them.
//
// Images already stored as JPEG or PNG are emitted verbatim (no recompression).
// Other encodings (JPEG2000 / JBIG2 / CCITT / raw samples) are decoded and
// re-encoded as PNG so downstream stages always get a usable bitmap.
//
// Requires DOCUCRAFT_HAS_PDFIN (MuPDF). Returns false (and logs) if the PDF has
// no embedded images — e.g. a born-digital text PDF that should go through the
// text pipeline instead.
bool parsePdfComic(const std::filesystem::path& path, ComicDocument* doc,
                   Logger* log, bool allowEmpty = false, bool indexOnly = false);

// Resolve an indexed image only when its preview sheet is requested.
bool readPdfComicImage(const std::filesystem::path& path, const ComicPage& ref,
                       std::vector<uint8_t>* data);

}  // namespace docucraft

#endif
