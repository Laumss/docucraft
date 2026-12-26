#ifndef DOCUCRAFT_UTIL_ZIP_WRITER_H_
#define DOCUCRAFT_UTIL_ZIP_WRITER_H_

#include <cstdint>
#include <filesystem>
#include <memory>
#include <string>

namespace docucraft {

class ZipWriter {
public:
    ZipWriter();
    ~ZipWriter();
    ZipWriter(const ZipWriter&) = delete;
    ZipWriter& operator=(const ZipWriter&) = delete;

    bool open(const std::filesystem::path& path);

    // Add an entry with raw data. Uses STORE (no compression) by default,
    // which is correct for already-compressed image data (JPEG/PNG).
    bool addEntry(const std::string& entryName, const uint8_t* data, size_t len);

    bool close();

private:
    struct Impl;
    std::unique_ptr<Impl> impl_;
};

}  // namespace docucraft

#endif
