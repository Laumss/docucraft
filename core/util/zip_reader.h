#ifndef DOCUCRAFT_UTIL_ZIP_READER_H_
#define DOCUCRAFT_UTIL_ZIP_READER_H_

#include <filesystem>
#include <memory>
#include <string>
#include <vector>

namespace docucraft {

// Thin RAII wrapper around minizip-ng's mz_zip_reader.
class ZipReader {
public:
    ZipReader();
    ~ZipReader();
    ZipReader(const ZipReader&) = delete;
    ZipReader& operator=(const ZipReader&) = delete;

    // DOCX requires a complete central directory. Other formats retain
    // the previous local-header recovery for damaged comic/EPUB archives.
    bool open(const std::filesystem::path& path, bool recover = true);
    void close();

    // Check a resource reference without decompressing its payload.
    bool contains(const std::string& entryName);

    // Read an entry into `out` by case-insensitive name match. Returns false
    // if not found or on read error.
    bool read(const std::string& entryName, std::vector<uint8_t>* out);

    // Convenience: read entry as UTF-8 string.
    bool readText(const std::string& entryName, std::string* out);

    // List all entry names in the archive.
    std::vector<std::string> entries();

private:
    struct Impl;
    std::unique_ptr<Impl> impl_;
};

}  // namespace docucraft

#endif
