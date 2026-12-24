#pragma once

#include <cstdint>
#include <filesystem>
#include <fstream>
#include <string>
#include <vector>

namespace fixture {
using Bytes = std::string;
inline void put(Bytes& data, size_t pos, uint32_t n, unsigned width = 4) {
    while (width) {
        data.at(pos + --width) = static_cast<char>(n);
        n >>= 8;
    }
}
inline Bytes number(uint32_t n, unsigned width = 4) {
    Bytes data(width, 0);
    put(data, 0, n, width);
    return data;
}
inline Bytes exth(uint32_t tag, const Bytes& value) {
    return number(tag) + number(value.size() + 8) + value;
}
inline Bytes header(const Bytes& text, unsigned version = 6, unsigned firstImage = 2,
                    const Bytes& extra = {}, unsigned extraCount = 0) {
    Bytes data(280, 0);
    put(data, 0, 1, 2);
    put(data, 4, text.size());
    put(data, 8, 1, 2);
    put(data, 10, 4096, 2);
    data.replace(16, 4, "MOBI");
    put(data, 20, 264);
    put(data, 28, 65001);
    put(data, 36, version);
    put(data, 108, firstImage);
    put(data, 128, 0x40);
    for (unsigned pos : {192, 244, 248, 252}) put(data, pos, UINT32_MAX);
    auto fields = exth(100, "Author") + exth(503, "Title") + extra;
    return data + "EXTH" + number(fields.size() + 12) + number(2 + extraCount) + fields;
}
inline void writeBook(const std::filesystem::path& path, const std::vector<Bytes>& records) {
    Bytes bytes(80 + records.size() * 8, 0);
    bytes.replace(60, 8, "BOOKMOBI");
    put(bytes, 76, records.size(), 2);
    for (size_t i = 0; i < records.size(); ++i) {
        put(bytes, 78 + i * 8, bytes.size());
        bytes += records[i];
    }
    std::ofstream(path, std::ios::binary) << bytes;
}
}
