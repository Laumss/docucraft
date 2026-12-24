#pragma once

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

struct PreviewParse;
struct PreviewUnit;

class PreviewCache {
public:
    static PreviewCache& instance();
    void release();
    int parseCount() const;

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

std::vector<PdfOcrRequest> previewOcrPlan(const Options& opts, const std::string& identity, int page);

}
