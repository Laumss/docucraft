#include "palmdb.h"
#include "util/cancel.h"

#include <algorithm>
#include <array>
#include <mupdf/fitz.h>

namespace docucraft {
namespace palm {
uint16_t be16(std::string_view b, size_t i) {
    if (i >= b.size() || b.size() - i < 2) return 0;
    return uint16_t(uint8_t(b[i])) << 8 | uint8_t(b[i + 1]);
}

uint32_t be32(std::string_view b, size_t i) {
    if (i >= b.size() || b.size() - i < 4) return 0;
    return uint32_t(be16(b, i)) << 16 | be16(b, i + 2);
}

std::string utf8(std::string_view bytes, uint32_t encoding) {
    if (encoding != 1252) return std::string(bytes);
    std::string result;
    result.reserve(bytes.size());
    for (unsigned char c : bytes) {
        if (currentJobCancelled()) return {};
        if (c < 128) result += char(c);
        else {
            char buffer[8];
            result.append(buffer, fz_runetochar(buffer, fz_unicode_from_windows_1252[c]));
        }
    }
    return result;
}

const char* imageExtension(std::string_view b) {
    if (b.substr(0,2) == "\xff\xd8") return ".jpg";
    if (b.substr(0,4) == "\x89PNG") return ".png";
    if (b.substr(0,3) == "GIF") return ".gif";
    if (b.substr(0,2) == "BM") return ".bmp";
    if (b.size() >= 12 && b.substr(0,4) == "RIFF" && b.substr(8,4) == "WEBP") return ".webp";
    return nullptr;
}
}  // namespace palm

using palm::be16;
using palm::be32;
using View = std::string_view;

std::string PalmDb::read(size_t index, size_t prefix) {
    if (index >= count() || currentJobCancelled()) return {};
    size_t size = std::min<size_t>(prefix, offsets[index+1] - offsets[index]);
    if (size > 50u * 1024 * 1024) return {};
    std::string data(size, 0);
    file.seekg(offsets[index]);
    for (size_t i = 0; i < size; i += 65536) {
        if (currentJobCancelled() ||
            !file.read(data.data() + i, std::min<size_t>(65536, size - i))) return {};
    }
    return data;
}

ink_status_t openPalmDb(const std::filesystem::path& path, PalmDb* db) {
    if (currentJobCancelled()) return INK_ERR_CANCELLED;
    if (!db) return INK_ERR_INVALID_OPTIONS;
    *db = {};
    db->file.open(path, std::ios::binary | std::ios::ate);
    if (!db->file) return INK_ERR_OPEN_INPUT;
    const auto length = db->file.tellg();
    if (length < 78 || length > UINT32_MAX) return INK_ERR_PARSE;
    db->file.seekg(0);
    std::string header(78, 0);
    if (!db->file.read(header.data(), 78)) return INK_ERR_PARSE;
    db->name = header.substr(0, std::min<size_t>(32, header.find('\0')));
    uint16_t count = be16(header, 76);
    if (!count || 78 + count * 8 > length) return INK_ERR_PARSE;
    uint32_t minimum = 78 + count * 8;
    for (unsigned i = 0; i < count; ++i) {
        if (currentJobCancelled()) return INK_ERR_CANCELLED;
        char row[8];
        if (!db->file.read(row, sizeof(row))) return INK_ERR_PARSE;
        uint32_t offset = be32(View(row,8), 0);
        if (offset < minimum || offset >= length) return INK_ERR_PARSE;
        db->offsets.push_back(offset);
        minimum = offset + 1;
    }
    db->offsets.push_back(uint32_t(length));
    return INK_OK;
}

namespace {
constexpr size_t maxText = 128u << 20;

ink_status_t readHeader(PalmDb& db, uint32_t base, MobiHeader& h, uint32_t& boundary) {
    const auto data = db.read(base);
    if (currentJobCancelled()) return INK_ERR_CANCELLED;
    if (data.size() < 16) return INK_ERR_PARSE;
    if (be16(data, 12)) return INK_ERR_DRM_PROTECTED;
    h.base = base;
    h.compression = be16(data, 0);
    h.textLength = be32(data, 4);
    h.textRecords = be16(data, 8);
    if (base + h.textRecords >= db.count()) return INK_ERR_PARSE;
    h.firstImage = base + h.textRecords + 1;
    if (data.compare(16, 4, "MOBI") != 0) {
        // Legacy PalmDOC PRC has only the 16-byte text header.
        return data.size() == 16 ? INK_OK : INK_ERR_PARSE;
    }
    auto size = be32(data, 20);
    if (size < 24 || size > data.size() - 16) return INK_ERR_PARSE;
    View hdr(data.data(), 16 + size);
    h.version = be32(hdr, 36);
    h.encoding = be32(hdr, 28);
    auto field = [&](size_t pos) {
        const auto n = be32(hdr, pos);
        return (n && n != UINT32_MAX) ? n : 0u;
    };
    if (auto first = field(108))
        h.firstImage = first < db.count() - base ? base + first : UINT32_MAX;
    h.huff = field(112);
    h.huffCount = field(116);
    if (h.version >= 5) h.extraFlags = be16(hdr, 242);
    h.ncx = field(244);
    if (h.version >= 8) {
        h.fdst = field(192);
        h.frag = field(248);
        h.skel = field(252);
    }
    uint32_t title = be32(hdr, 84), length = be32(hdr, 88);
    if (title < data.size() && length <= data.size() - title)
        h.title = palm::utf8(View(data).substr(title, length), h.encoding);
    if (!(be32(hdr, 128) & 0x40)) return INK_OK;
    View exth = View(data).substr(hdr.size());
    const auto bytes = be32(exth,4);
    if (exth.substr(0,4) != "EXTH" || bytes < 12 || bytes > exth.size()) return INK_ERR_PARSE;
    size_t cursor = 12;
    uint32_t fields = be32(exth, 8);
    for (uint32_t i = 0; i < fields; ++i) {
        if (currentJobCancelled()) return INK_ERR_CANCELLED;
        uint32_t type = be32(exth, cursor), len = be32(exth, cursor + 4);
        if (len < 8 || len > bytes - cursor) return INK_ERR_PARSE;
        View value = exth.substr(cursor + 8, len - 8);
        if (type == 100 && h.author.empty()) h.author = palm::utf8(value, h.encoding);
        if (type == 503 && !value.empty()) h.title = palm::utf8(value, h.encoding);
        if (type == 201 && value.size() == 4) h.coverOffset = be32(value, 0);
        if (type == 202 && value.size() == 4) h.thumbnailOffset = be32(value, 0);
        if (type == 121 && value.size() == 4) boundary = be32(value, 0);
        if (type == 122) h.fixedLayout = value == "true" || value == "1" || be32(value,0) == 1;
        cursor += len;
    }
    return INK_OK;
}

bool stripTrailer(View& data, uint16_t flags) {
    for (unsigned more = flags >> 1; more; more >>= 1) {
        if (!(more & 1)) continue;
        // Each entry ends with its own length, a reverse variable-width
        // integer. The high bit marks the last byte read (towards the front).
        uint32_t length = 0;
        for (unsigned n = 0; ; ++n) {
            if (n >= 4 || n >= data.size()) return false;
            uint8_t b = data[data.size() - 1 - n];
            length |= unsigned(b & 127) << (n * 7);
            if (b & 128) {
                if (length <= n || length > data.size()) return false;
                break;
            }
        }
        data.remove_suffix(length);
    }
    if (flags & 1) {
        if (data.empty()) return false;
        size_t length = (data.back() & 3) + 1;
        if (length > data.size()) return false;
        data.remove_suffix(length);
    }
    return true;
}

bool palmDoc(View bytes, std::string& out, size_t limit) {
    const size_t start = out.size();
    for (size_t i = 0; i < bytes.size(); ) {
        if (currentJobCancelled() || out.size() >= limit) return false;
        unsigned c = uint8_t(bytes[i++]);
        if (c && c <= 8) {
            if (c > bytes.size() - i) return false;
            out.append(bytes.substr(i, c));
            i += c;
        } else if (c < 128) out += char(c);
        else if (c >= 192) {
            out += ' ';
            out += char(c ^ 128);
        } else {
            if (i >= bytes.size()) return false;
            unsigned pair = (c & 63) << 8 | uint8_t(bytes[i++]);
            size_t offset = pair >> 3;
            if (!offset || offset > out.size() - start) return false;
            for (unsigned k = 0; k < (pair & 7) + 3; ++k)
                out += out[out.size() - offset];
        }
    }
    return out.size() <= limit;
}

// HUFF maps codes to reverse-numbered dictionary slots. Each CDIC phrase
// is either literal or another stream of codes. Memoize expansions and
// reject cycles before recursing into a phrase.
class HuffDic {
    struct Phrase { std::string data; bool literal; bool busy = false; };
    std::vector<Phrase> dict;
    std::array<uint32_t,256> prefixes{};
    std::array<uint32_t,33> low{}, high{};
    size_t stored = 0;

public:
    bool load(PalmDb& db, const MobiHeader& h) {
        size_t start = size_t(h.base) + h.huff;
        if (!h.huff || h.huffCount < 2 || start >= db.count() || h.huffCount > db.count() - start)
            return false;
        auto header = db.read(start);
        if (header.compare(0,4,"HUFF") || be32(header,4) != 24) return false;
        size_t p = be32(header,8), q = be32(header,12);
        if (p + 1024 > header.size() || q + 256 > header.size()) return false;
        for (unsigned i = 0; i < 256; ++i) prefixes[i] = be32(header, p + 4*i);
        for (unsigned i = 1; i <= 32; ++i) {
            low[i] = be32(header, q);
            high[i] = be32(header, q+4);
            q += 8;
        }
        uint32_t total = 0;
        for (unsigned k = 1; k < h.huffCount; ++k) {
            auto data = db.read(start + k);
            if (data.compare(0,4,"CDIC") || be32(data,4) != 16) return false;
            unsigned bits = be32(data,12);
            if (k == 1) total = be32(data,8);
            if (!total || total != be32(data,8) || bits > 16 || total > 1000000) return false;
            size_t count = std::min<size_t>(total - dict.size(), 1u << bits);
            if (16 + 2*count > data.size()) return false;
            for (size_t i = 0; i < count; ++i) {
                if (currentJobCancelled()) return false;
                size_t pos = 16 + be16(data,16 + 2*i);
                unsigned field = be16(data,pos), len = field & 0x7fff;
                if (pos < 16 + 2*count || pos + 2 + len > data.size()) return false;
                stored += len;
                if (stored > maxText) return false;
                dict.push_back({data.substr(pos+2,len), (field & 0x8000) != 0});
            }
        }
        return dict.size() == total;
    }

    bool decode(View data, std::string& out, size_t limit, unsigned depth = 0) {
        if (depth >= 32) return false;
        uint64_t buffer = 0;
        unsigned bits = 0;
        while (bits || !data.empty()) {
            if (currentJobCancelled()) return false;
            while (bits < 32 && !data.empty()) {
                buffer = (buffer << 8) | uint8_t(data.front());
                bits += 8;
                data.remove_prefix(1);
            }
            uint32_t top = uint32_t(bits >= 32 ? buffer >> (bits - 32) : buffer << (32 - bits));
            uint32_t entry = prefixes[top >> 24];
            unsigned n = entry & 31;
            if (!n) return false;
            uint32_t maxCode = entry >> 8;
            if (!(entry & 128)) {
                while (n <= 32 && (top >> (32-n)) < low[n]) ++n;
                if (n > 32) return false;
                maxCode = high[n];
            }
            if (n > bits) break; // zero-padding at the end of this record
            uint32_t index = maxCode - (top >> (32-n));
            if (index >= dict.size()) return false;
            auto& phrase = dict[index];
            if (!phrase.literal) {
                if (phrase.busy) return false;
                phrase.busy = true;
                std::string expanded;
                if (!decode(phrase.data, expanded, limit - out.size(), depth + 1)) return false;
                stored = stored - phrase.data.size() + expanded.size();
                if (stored > maxText) return false;
                phrase = {std::move(expanded), true};
            }
            if (phrase.data.size() > limit - out.size()) return false;
            out += phrase.data;
            bits -= n;
        }
        return true;
    }
};
}  // namespace

ink_status_t parseMobiHeader(PalmDb& db, MobiHeader* header) {
    if (!header) return INK_ERR_INVALID_OPTIONS;
    *header = {};
    uint32_t boundary = UINT32_MAX;
    auto status = readHeader(db, 0, *header, boundary);
    if (status != INK_OK) return status;
    if (header->version < 8 && boundary && boundary != UINT32_MAX) {
        // EXTH 121 usually points immediately past BOUNDARY. Some producers
        // point to the BOUNDARY record itself.
        if (boundary >= db.count()) return INK_ERR_PARSE;
        if (db.read(boundary,8) == "BOUNDARY") ++boundary;
        MobiHeader kf8;
        uint32_t unused = UINT32_MAX;
        status = readHeader(db, boundary, kf8, unused);
        if (status != INK_OK) return status;
        if (kf8.version < 8) return INK_ERR_PARSE;
        kf8.firstImage = header->firstImage;
        if (kf8.title.empty()) kf8.title = header->title;
        if (kf8.author.empty()) kf8.author = header->author;
        if (kf8.coverOffset == UINT32_MAX) kf8.coverOffset = header->coverOffset;
        if (kf8.thumbnailOffset == UINT32_MAX) kf8.thumbnailOffset = header->thumbnailOffset;
        kf8.fixedLayout |= header->fixedLayout;
        *header = std::move(kf8);
    }
    if (header->title.empty()) header->title = palm::utf8(db.name, header->encoding);
    return currentJobCancelled() ? INK_ERR_CANCELLED : INK_OK;
}

// The picker only needs a single image. Never decompress text or scan the book's pages.
std::string readMobiCover(const std::filesystem::path& path) {
    PalmDb db;
    MobiHeader header;
    if (openPalmDb(path, &db) != INK_OK || parseMobiHeader(db, &header) != INK_OK ||
        header.firstImage >= db.count()) return {};
    auto image = [&](uint32_t offset) -> std::string {
        if (offset >= db.count() - header.firstImage) return {};
        const size_t index = header.firstImage + offset;
        if (db.offsets[index + 1] - db.offsets[index] > (12u << 20) ||
            !palm::imageExtension(db.read(index, 12))) return {};
        return db.read(index);
    };
    if (header.coverOffset == UINT32_MAX && header.thumbnailOffset == UINT32_MAX)
        return image(0);
    auto cover = image(header.coverOffset);
    if (cover.empty()) return image(header.thumbnailOffset);
    return cover;
}

ink_status_t decompressMobiText(PalmDb& db, const MobiHeader& h, std::string* text) {
    if (!text) return INK_ERR_INVALID_OPTIONS;
    text->clear();
    if (currentJobCancelled()) return INK_ERR_CANCELLED;
    if (h.textLength > maxText) return INK_ERR_PARSE;
    HuffDic huff;
    if (h.compression == 17480 && !huff.load(db,h))
        return currentJobCancelled() ? INK_ERR_CANCELLED : INK_ERR_PARSE;
    const size_t limit = h.textLength + 4096; // allow padding in the final text record
    for (unsigned i = 1; i <= h.textRecords; ++i) {
        auto record = db.read(h.base + i);
        if (currentJobCancelled()) return INK_ERR_CANCELLED;
        View data(record);
        if (!stripTrailer(data, h.extraFlags)) return INK_ERR_PARSE;
        if (h.compression == 1) {
            if (data.size() > limit - text->size()) return INK_ERR_PARSE;
            text->append(data);
        } else if (h.compression == 2) {
            if (!palmDoc(data, *text, limit)) return currentJobCancelled() ? INK_ERR_CANCELLED : INK_ERR_PARSE;
        } else if (h.compression == 17480) {
            if (!huff.decode(data, *text, limit)) return currentJobCancelled() ? INK_ERR_CANCELLED : INK_ERR_PARSE;
        } else return INK_ERR_PARSE;
    }
    if (text->size() < h.textLength) return INK_ERR_PARSE;
    text->resize(h.textLength);
    return INK_OK;
}
}  // namespace docucraft
