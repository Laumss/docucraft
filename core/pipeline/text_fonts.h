#pragma once

#include <memory>
#include <vector>

#include "document.h"
#include "layout/font_set.h"
#include "logger.h"
#include "pipeline/text_pipeline.h"
#include "render/font_face.h"

namespace docucraft {

// The faces the text layout and page raster use: the configured fonts plus
// the document's embedded fonts, bound into one FontSet.
struct TextFonts {
    FontFace regular, bold, mono, sans, kai, fallback;
    std::vector<std::unique_ptr<FontFace>> embedded;
    FontSet set;
};

// embeddedBytes[i] holds doc.embeddedFonts[i]. Embedded fonts that do not
// open are skipped with a warning to log (may be null). False when the
// regular face does not open.
bool openTextFonts(const LoadedFontBytes& bytes, const Document& doc,
                   const std::vector<FontBytes>& embeddedBytes, Logger* log, TextFonts* out);

}  // namespace docucraft
