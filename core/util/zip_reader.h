#ifndef DOCUCRAFT_UTIL_ZIP_READER_H_
#define DOCUCRAFT_UTIL_ZIP_READER_H_

#include <filesystem>
#include <memory>
#include <string>
#include <vector>

namespace docucraft {

class ZipReader {
public:
    ZipReader();
    ~ZipReader();
    ZipReader(const ZipReader&) = delete;
    ZipReader& operator=(const ZipReader&) = delete;

    bool open(const std::filesystem::path& path, bool recover = true);
    void close();

    bool contains(const std::string& entryName);

    bool read(const std::string& entryName, std::vector<uint8_t>* out);

    bool readText(const std::string& entryName, std::string* out);

    std::vector<std::string> entries();

private:
    struct Impl;
    std::unique_ptr<Impl> impl_;
};

}

#endif
