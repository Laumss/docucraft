#include "zip_writer.h"

#include <mz.h>
#include <mz_strm.h>
#include <mz_zip.h>
#include <mz_zip_rw.h>

namespace docucraft {

struct ZipWriter::Impl {
    void* writer = nullptr;
    bool  isOpen = false;
    std::string path;
    uint64_t entries = 0;
};

ZipWriter::ZipWriter() : impl_(std::make_unique<Impl>()) {
    impl_->writer = mz_zip_writer_create();
}

ZipWriter::~ZipWriter() {
    // Deleting the writer also closes an abandoned archive.
    if (impl_->writer) mz_zip_writer_delete(&impl_->writer);
}

bool ZipWriter::open(const std::filesystem::path& path) {
    if (!impl_->writer) return false;
    if (impl_->isOpen) close();
    impl_->path = path.u8string();
    impl_->entries = 0;
    int32_t rc = mz_zip_writer_open_file(impl_->writer, impl_->path.c_str(), 0, 0);
    impl_->isOpen = (rc == MZ_OK);
    return impl_->isOpen;
}

bool ZipWriter::addEntry(const std::string& entryName, const uint8_t* data, size_t len) {
    if (!impl_->writer || !impl_->isOpen || len > INT32_MAX) return false;

    mz_zip_file file_info = {};
    file_info.filename = entryName.c_str();
    file_info.compression_method = MZ_COMPRESS_METHOD_STORE;
    file_info.uncompressed_size = (int64_t)len;

    if (mz_zip_writer_entry_open(impl_->writer, &file_info) != MZ_OK)
        return false;

    int32_t written = 0;
    if (len > 0)
        written = mz_zip_writer_entry_write(impl_->writer, data, (int32_t)len);

    const auto status = mz_zip_writer_entry_close(impl_->writer);
    if (status != MZ_OK || written != (int32_t)len) return false;
    ++impl_->entries;
    return true;
}

bool ZipWriter::close() {
    if (impl_->writer && impl_->isOpen) {
        int32_t rc = mz_zip_writer_close(impl_->writer);
        impl_->isOpen = false;
        if (rc != MZ_OK) return false;

        // minizip-ng can lose the final buffered flush error. Check the
        // on-disk central directory without recovering from local headers
        // or loading the image payloads into memory.
        void* reader = mz_zip_reader_create();
        if (!reader) return false;
        void* zip = nullptr;
        uint64_t count = 0;
        const bool valid = mz_zip_reader_set_recover(reader, 0) == MZ_OK &&
            mz_zip_reader_open_file(reader, impl_->path.c_str()) == MZ_OK &&
            mz_zip_reader_get_zip_handle(reader, &zip) == MZ_OK &&
            mz_zip_get_number_entry(zip, &count) == MZ_OK && count == impl_->entries &&
            (count == 0 || mz_zip_reader_goto_first_entry(reader) == MZ_OK);
        mz_zip_reader_delete(&reader);
        return valid;
    }
    return true;
}

}  // namespace docucraft
