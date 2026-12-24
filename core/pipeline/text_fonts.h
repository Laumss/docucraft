#pragma once

#include <memory>
#include <vector>

#include "document.h"
#include "layout/font_set.h"
#include "logger.h"
#include "pipeline/text_pipeline.h"
#include "render/font_face.h"

namespace docucraft {

struct TextFonts {
    FontFace regular, bold, mono, sans, kai, fallback;
    std::vector<std::unique_ptr<FontFace>> embedded;
    FontSet set;
};

bool openTextFonts(const LoadedFontBytes& bytes, const Document& doc,
                   const std::vector<FontBytes>& embeddedBytes, Logger* log, TextFonts* out);

}
