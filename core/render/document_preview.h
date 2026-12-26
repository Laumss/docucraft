#pragma once

// Document preview of the conversion panel (ink_preview_outline,
// ink_preview_page): the user's file laid out with the panel's options, one
// unit at a time. A unit is a section of a flow document (TXT, Markdown,
// EPUB, MOBI, DOCX; a .bilingual.json input is one unit), a source page of a
// PDF or a source image of a comic. Page units have an empty title and chars 0.
//
// Parses and laid-out units are kept in PreviewCache, which shares nothing
// with the conversion session cache (pipeline/session_cache.h). Of the
// conversion's files the preview only reads the OCR cache (ocrCacheDir); its
// own OCR results go to Options::previewOcrCacheDir.

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include "preview_request.h"
#include "ocr/pdf_ocr.h"
#include "options.h"

namespace docucraft {

struct PreviewParse;   // render/document_preview.cpp
struct PreviewUnit;

class PreviewCache {
public:
    // Its own singleton: no state is shared with SessionCache.
    static PreviewCache& instance();
    void release();
    // Parses completed since the process started (tests).
    int parseCount() const;

    // One document parse (up to six source pages for PDF text) and one layout;
    // another key misses. A store is dropped when release() ran after
    // `generation` was read, so a request outliving the panel leaves the
    // cache empty.
    uint64_t generation() const;
    std::shared_ptr<const PreviewParse> parse(const std::string& key) const;
    void storeParse(const std::string& key, std::shared_ptr<const PreviewParse> value,
                    uint64_t generation);
    std::shared_ptr<PreviewUnit> unit(const std::string& key) const;
    void storeUnit(const std::string& key, std::shared_ptr<PreviewUnit> value, uint64_t generation);

private:
    PreviewCache() = default;
    mutable std::mutex mutex_;
    uint64_t generation_ = 0;
    std::string unitKey_;
    using ParseList = std::vector<std::pair<std::string, std::shared_ptr<const PreviewParse>>>;
    ParseList parsed_;
    std::shared_ptr<PreviewUnit> unit_;
    std::atomic<int> parses_{0};
};

// Read the formal cache first; only the missing page is computed into the preview cache.
std::vector<PdfOcrRequest> previewOcrPlan(const Options& opts, const std::string& identity, int page);

}  // namespace docucraft
