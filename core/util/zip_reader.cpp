#include "zip_reader.h"

#include "cancel.h"

#include <array>
#include <cctype>
#include <unordered_map>

#include <mz.h>
#include <mz_strm.h>
#include <mz_zip.h>
#include <mz_zip_rw.h>

namespace docucraft {

// Match minizip's case-insensitive path comparison, including slash aliases.
static std::string entryKey(std::string name) {
    for (char& c : name)
        c = c == '\\' ? '/' : static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    return name;
}

struct ZipReader::Impl {
    std::unordered_map<std::string, int64_t> offsets;
    void* reader = nullptr;
    bool  isOpen = false;
};

ZipReader::ZipReader() : impl_(std::make_unique<Impl>()) {
    impl_->reader = mz_zip_reader_create();
}

ZipReader::~ZipReader() {
    close();
    if (impl_->reader) mz_zip_reader_delete(&impl_->reader);
}

bool ZipReader::open(const std::filesystem::path& path, bool recover) {
    if (!impl_->reader) return false;
    if (impl_->isOpen) close();

    if (currentJobCancelled() || mz_zip_reader_set_recover(impl_->reader, recover) != MZ_OK) return false;
    impl_->isOpen = mz_zip_reader_open_file(impl_->reader, path.u8string().c_str()) == MZ_OK;
    return impl_->isOpen;
}

void ZipReader::close() {
    if (impl_->reader && impl_->isOpen) {
        impl_->offsets.clear();
        mz_zip_reader_close(impl_->reader);
        impl_->isOpen = false;
    }
}

bool ZipReader::contains(const std::string& entryName) {
    if (!impl_->isOpen || currentJobCancelled()) return false;
    if (!impl_->offsets.empty()) return impl_->offsets.count(entryKey(entryName)) != 0;
    return mz_zip_reader_locate_entry(impl_->reader, entryName.c_str(), 1) == MZ_OK;
}

bool ZipReader::read(const std::string& entryName, std::vector<uint8_t>* out) {
    if (!impl_->reader || !impl_->isOpen || !out) return false;
    if (currentJobCancelled()) return false;
    // Seek before locate: minizip checks the current entry first and refreshes
    // the reader's file_info. Unlisted archives retain the normal search.
    if (!impl_->offsets.empty()) {
        auto it = impl_->offsets.find(entryKey(entryName));
        if (it == impl_->offsets.end()) return false;
        void* zip = nullptr;
        if (mz_zip_reader_get_zip_handle(impl_->reader, &zip) != MZ_OK ||
            mz_zip_goto_entry(zip, it->second) != MZ_OK) return false;
    }
    if (mz_zip_reader_locate_entry(impl_->reader, entryName.c_str(), 1) != MZ_OK) {
        return false;
    }
    mz_zip_file* info = nullptr;
    if (mz_zip_reader_entry_get_info(impl_->reader, &info) != MZ_OK || !info) {
        return false;
    }
    const int64_t expected = info->uncompressed_size;
    if (expected < 0 || expected > INT32_MAX || currentJobCancelled()) return false;
    if (mz_zip_reader_entry_open(impl_->reader) != MZ_OK) return false;

    // A corrupt entry can advertise gigabytes. Grow only with decoded data,
    // and publish nothing on cancellation, short read or a failed CRC.
    std::array<uint8_t, 32768> chunk;
    std::vector<uint8_t> data;
    bool complete = false;
    while (!currentJobCancelled()) {
        const int32_t n = mz_zip_reader_entry_read(impl_->reader, chunk.data(), (int32_t)chunk.size());
        if (n <= 0) {
            complete = n == 0 && data.size() == (size_t)expected;
            break;
        }
        if (data.size() + (size_t)n > (size_t)expected) break;
        data.insert(data.end(), chunk.begin(), chunk.begin() + n);
    }
    if (mz_zip_reader_entry_close(impl_->reader) != MZ_OK || !complete) return false;
    *out = std::move(data);
    return true;
}

bool ZipReader::readText(const std::string& entryName, std::string* out) {
    if (!out) return false;
    std::vector<uint8_t> buf;
    if (!read(entryName, &buf)) return false;
    out->assign(buf.begin(), buf.end());
    return true;
}

std::vector<std::string> ZipReader::entries() {
    std::vector<std::string> result;
    if (!impl_->reader || !impl_->isOpen) return result;

    // Reuse this directory pass for random reads of chapters and images.
    void* zip = nullptr;
    mz_zip_reader_get_zip_handle(impl_->reader, &zip);
    impl_->offsets.clear();
    int32_t rc = mz_zip_reader_goto_first_entry(impl_->reader);
    while (rc == MZ_OK && !currentJobCancelled()) {
        mz_zip_file* info = nullptr;
        if (mz_zip_reader_entry_get_info(impl_->reader, &info) == MZ_OK && info) {
            if (info->filename && info->filename[0]) {
                result.emplace_back(info->filename);
                if (zip) impl_->offsets.emplace(entryKey(result.back()), mz_zip_get_entry(zip));
            }
        }
        rc = mz_zip_reader_goto_next_entry(impl_->reader);
    }
    if (rc != MZ_END_OF_LIST) impl_->offsets.clear();
    return result;
}

}  // namespace docucraft
