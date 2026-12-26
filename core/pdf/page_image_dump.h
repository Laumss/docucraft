#ifndef DOCUCRAFT_PDF_PAGE_IMAGE_DUMP_H_
#define DOCUCRAFT_PDF_PAGE_IMAGE_DUMP_H_

#include <cstddef>
#include <cstdint>
#include <filesystem>
#include <map>
#include <memory>
#include <mutex>
#include <set>
#include <string>
#include <utility>
#include <vector>

namespace docucraft {

struct Bitmap8;
struct Logger;
struct Options;
class StreamingPdfWriter;

// Test aid behind Options::pageImageDir: keeps every finished page bitmap of
// one PDF conversion as <dir>/p0001.jpg, p0002.jpg ... (grey JPEG at
// Options::jpegQuality, page size), numbered by output leaf: the PDF page, or
// the left/right half of a sheet when split-landscape pairs two leaves.
//
//   <pageImageDir>/<output stem>-<id>/manifest.json
//
// id is 32 hex digits, also written as the PDF trailer /ID so a reader finds
// the folder from the PDF after it is renamed, moved or copied (the core and
// plugin output caches copy the PDF bytes, so a copy keeps pointing at the
// folder that holds its pages). manifest.json is written when the folder is
// created (status "running"), by finish() ("complete"), and otherwise by the
// destructor ("incomplete": cancelled or failed). Dispatch publishes only
// completed jobs and removes its own staging directory on failure.
// The complete manifest also lists the PDF bookmarks ("outline": title, level,
// 0-based PDF page "sheet"), so the plugin's page grid can show chapters.
//
// Declare it before the ThreadPool that renders pages: the pool joins first,
// so every queued save() has finished before the destructor writes the
// manifest.
class PageImageDump {
public:
    // nullptr when opts.pageImageDir is empty or the folder cannot be made.
    static std::unique_ptr<PageImageDump> create(const Options& opts,
                                                 const std::filesystem::path& output,
                                                 const std::filesystem::path& input,
                                                 Logger* log);
    ~PageImageDump();

    PageImageDump(const PageImageDump&) = delete;
    PageImageDump& operator=(const PageImageDump&) = delete;

    const std::string& id() const { return id_; }

    // Thread-safe. leaf1 is the 1-based output leaf.
    void save(int leaf1, const Bitmap8& page);
    // The same with the page already encoded at Options::jpegQuality.
    void saveEncoded(int leaf1, const uint8_t* jpeg, std::size_t size, int width, int height);

    // Pages were saved in reading order, then the PDF reversed its page order
    // (StreamingPdfWriter::reversePageOrder): renumbers the files of the first
    // `leaves` leaves so leaf k is PDF page k again, and marks the manifest
    // "reversePages" from then on. Single-leaf sheets only; call before
    // finish(). Create the dump with Options::reversePages off in that case,
    // so a running manifest does not claim the reading-order files reversed.
    void reverseLeaves(int leaves);

    // Call after pdf.close(): takes the page count and bookmarks from pdf.
    // leavesPerSheet: 2 when split-landscape pairs leaves, else 1.
    // leafWidth/leafHeight in the manifest are the most common saved size;
    // "leafSizesVary" is set when saved pages differ in size.
    void finish(const StreamingPdfWriter& pdf, int leavesPerSheet);

private:
    PageImageDump() = default;
    void writeManifest(const char* status);

    std::string id_;
    std::filesystem::path dir_;
    std::string output_;   // UTF-8, for the manifest
    std::string input_;
    std::string created_;
    int quality_ = 90;
    int leafW_ = 0;
    int leafH_ = 0;
    int sheets_ = 0;
    int leavesPerSheet_ = 1;
    int spreadGap_ = 0;
    bool spreadLeftOnTop_ = false;
    bool reversePages_ = false;
    struct Chapter {
        std::string title;
        int level = 1;
        int sheet = 0;
    };
    std::vector<Chapter> outline_;
    bool finished_ = false;
    Logger* log_ = nullptr;

    std::mutex mu_;
    std::set<int> saved_;
    std::map<std::pair<int, int>, int> sizeCounts_;   // saved width × height → pages
    int failures_ = 0;
};

}  // namespace docucraft

#endif  // DOCUCRAFT_PDF_PAGE_IMAGE_DUMP_H_
