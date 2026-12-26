#include "parser/palmdb.h"
#include "mobi_fixture.h"

#include <cassert>

using namespace docucraft;
using namespace fixture;

int main() {
    auto path = std::filesystem::temp_directory_path() / "docucraft-palmdb-test.prc";
    PalmDb db;
    MobiHeader h;
    Bytes text;
    auto read = [&] {
        auto status = openPalmDb(path, &db);
        if (status == INK_OK) status = parseMobiHeader(db, &h);
        if (status == INK_OK) status = decompressMobiText(db, h, &text);
        db = {};
        return status;
    };
    const Bytes cover = "\xff\xd8" "cover", thumb = "GIFthumbnail";
    for (auto version : {6, 8}) {
        auto meta = exth(201, number(1)) + exth(202, number(2));
        auto book = header("sample", version, 2, meta, 2);
        writeBook(path, {book, "sample", "GIFbody", cover, thumb});
        assert(readMobiCover(path) == cover);
        writeBook(path, {book, "sample", "GIFbody", "not an image", thumb});
        assert(readMobiCover(path) == thumb);
        put(book, 12, 1, 2);
        writeBook(path, {book, "sample", "GIFbody", cover, thumb});
        assert(readMobiCover(path).empty());
    }
    writeBook(path, {header("sample"), "sample", cover});
    assert(readMobiCover(path) == cover);
    writeBook(path, {header("sample", 8, 2, exth(201, number(0xfffffffe)), 1), "sample", "data"});
    assert(readMobiCover(path).empty());
    auto record = header("abcabc a", 6, 2, exth(201, number(3)), 1);
    put(record, 0, 2, 2);
    put(record, 242, 7, 2);
    writeBook(path, {record, "abc\x80\x18\xe1\xa4\x01XY\x83Z\x82"});
    assert(read() == INK_OK && text == "abcabc a");
    assert(h.title == "Title" && h.author == "Author" && h.coverOffset == 3);
    writeBook(path, {record, "abc\x90"});
    assert(read() == INK_ERR_PARSE);
    put(record, 12, 2, 2);
    writeBook(path, {record, "encrypted"});
    assert(read() == INK_ERR_DRM_PROTECTED);
    std::fstream(path, std::ios::binary | std::ios::in | std::ios::out).seekp(86) << number(1000000);
    assert(read() == INK_ERR_PARSE);

    // Two one-bit codes, 1 -> A and 0 -> B. The table stores the highest
    // code at this length in its upper 24 bits.
    record = header("ABBAABAB");
    put(record, 0, 17480, 2);
    put(record, 112, 2);
    put(record, 116, 2);
    Bytes huff = "HUFF" + number(24) + number(24) + number(1048) + Bytes(8,0);
    for (int i = 0; i < 256; ++i) huff += number(0x181);
    huff += number(0) + number(1) + Bytes(248, 0);
    auto cdic = "CDIC" + number(16) + number(2) + number(1)
        + number(4,2) + number(7,2) + number(0x8001,2) + "A" + number(0x8001,2) + "B";
    writeBook(path, {record, "\x9a", huff, cdic});
    assert(read() == INK_OK && text == "ABBAABAB");
    put(cdic, 20, 1, 2);
    cdic[22] = 0; // eight references to the second dictionary entry
    put(record,4,15);
    writeBook(path, {record, "\x80", huff, cdic});
    assert(read() == INK_OK && text == std::string(15, 'B'));
    cdic[22] = static_cast<char>(0xff);
    writeBook(path, {record, "\x9a", huff, cdic});
    assert(read() == INK_ERR_PARSE);
    std::filesystem::remove(path);
}
