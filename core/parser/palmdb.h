#pragma once

#include "docucraft/api.h"

#include <cstdint>
#include <filesystem>
#include <fstream>
#include <string>
#include <string_view>
#include <vector>

namespace docucraft {

// Seek to individual records. A comic may be much larger than the memory
// available on the device, so inspection reads only its record signatures.
struct PalmDb {
    std::ifstream file;
    std::string name;
    std::vector<uint32_t> offsets; // last entry is the size of the file

    size_t count() const { return offsets.empty() ? 0 : offsets.size() - 1; }
    std::string read(size_t index, size_t prefix = SIZE_MAX);
};

struct MobiHeader {
    uint32_t base = 0; // selected PalmDOC record
    uint32_t version = 0, encoding = 1252;
    uint32_t textLength = 0;
    uint16_t compression = 0, textRecords = 0, extraFlags = 0;
    uint32_t firstImage = UINT32_MAX, coverOffset = UINT32_MAX, thumbnailOffset = UINT32_MAX;
    uint32_t huff = 0, huffCount = 0;
    uint32_t fdst = 0, skel = 0, frag = 0, ncx = 0;
    bool fixedLayout = false;
    std::string title, author;
};

ink_status_t openPalmDb(const std::filesystem::path& path, PalmDb* db);
ink_status_t parseMobiHeader(PalmDb& db, MobiHeader* header);
std::string readMobiCover(const std::filesystem::path& path);
ink_status_t decompressMobiText(PalmDb& db, const MobiHeader& header, std::string* text);

namespace palm {
uint16_t be16(std::string_view bytes, size_t pos);
uint32_t be32(std::string_view bytes, size_t pos);
std::string utf8(std::string_view bytes, uint32_t encoding);
const char* imageExtension(std::string_view signature);
}
}  // namespace docucraft
