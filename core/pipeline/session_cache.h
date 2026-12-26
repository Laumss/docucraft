#pragma once

#include "pipeline.h"
#include <memory>
#include <mutex>
#include <optional>

namespace docucraft {

struct Document;
struct LayoutResult;
struct ComicDocument;
class MupdfEpubEngine;

enum class SessionKind { None, Text, Comic, EpubMupdf, PdfRaster };

struct ConvertSession {
    std::string fileKey;
    std::string parseKey;
    std::string layoutKey;
    std::string fullKey;
    std::filesystem::path lastOutput;
    SessionKind kind = SessionKind::None;
    std::string outputIdentity;
    std::shared_ptr<const Document> text;
    std::shared_ptr<const LayoutResult> layout;
    std::shared_ptr<const ComicDocument> comic;
    std::shared_ptr<MupdfEpubEngine> epub;
    // Changing typography does not require rescanning every XHTML chapter.
    std::optional<bool> epubHasMath;
};

// path|mtime|size, or path|unavailable when the file cannot be read.
std::string fileIdentity(const std::filesystem::path& input);
std::string parseFingerprint(const std::filesystem::path& in, const Options& opts);
std::string layoutFingerprint(const Options& o);

// Each call works on an isolated snapshot. The lock protects only checkout
// and publication, never parsing, rendering or callbacks.
class SessionCache {
public:
    static SessionCache& instance();
    ConvertSession checkout(const std::filesystem::path& input, const Options& options);
    bool reuse(const ConvertSession& session, const std::filesystem::path& staged, Logger* log);
    ink_status_t publish(ConvertSession session, const std::filesystem::path& staged,
                         const std::filesystem::path& output, bool keepSession);

private:
    std::mutex mutex_;
    ConvertSession cached_;
};

}  // namespace docucraft
