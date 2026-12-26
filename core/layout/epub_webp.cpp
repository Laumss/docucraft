#include "util/cancel.h"
#include "epub_webp.h"

#include <cctype>
#include <cstdio>
#include <cstring>
#include <string>
#include <string_view>
#include <vector>

#include <webp/decode.h>

#include "../encode/jpeg.h"
#include "../logger.h"
#if DOCUCRAFT_HAS_EPUB
#include "../parser/epub_footnotes.h"
#endif
#include "../render/page_raster.h"

namespace docucraft {

namespace {

constexpr int kJpegQuality = 92;

std::string lowerExt(const std::string& name) {
    const size_t slash = name.find_last_of('/');
    const size_t dot = name.find_last_of('.');
    if (dot == std::string::npos || (slash != std::string::npos && dot < slash)) return {};
    std::string ext = name.substr(dot + 1);
    for (char& c : ext) c = (char)std::tolower((unsigned char)c);
    return ext;
}

bool isWebpBytes(const unsigned char* d, size_t n) {
    return n >= 12 && std::memcmp(d, "RIFF", 4) == 0 && std::memcmp(d + 8, "WEBP", 4) == 0;
}

// Entries that can hold a picture: WebP files are sometimes named .jpg/.png.
bool mayBePicture(const std::string& name) {
    const std::string ext = lowerExt(name);
    return ext == "webp" || ext == "jpg" || ext == "jpeg" || ext == "png" ||
           ext == "gif" || ext == "bmp" || ext.empty();
}

bool entryIsWebp(fz_context* ctx, fz_archive* arch, const char* name) {
    unsigned char head[12];
    size_t n = 0;
    fz_stream* s = nullptr;
    fz_var(s);
    fz_try(ctx) {
        s = fz_open_archive_entry(ctx, arch, name);
        n = fz_read(ctx, s, head, sizeof(head));
    }
    fz_always(ctx) { fz_drop_stream(ctx, s); }
    fz_catch(ctx) { n = 0; }
    return isWebpBytes(head, n);
}

// One WebP picture re-encoded for MuPDF; nullptr when libwebp cannot decode it
// (animated WebP needs the demux library), the entry is then copied as is.
fz_buffer* reencodeWebp(fz_context* ctx, const unsigned char* data, size_t len) {
    WebPBitstreamFeatures features;
    if (WebPGetFeatures(data, len, &features) != VP8_STATUS_OK) return nullptr;
    int w = 0, h = 0;
    uint8_t* rgba = WebPDecodeRGBA(data, len, &w, &h);
    if (!rgba) return nullptr;
    auto luma = [](const uint8_t* p) -> unsigned {
        return ((unsigned)p[0] * 77 + (unsigned)p[1] * 150 + (unsigned)p[2] * 29) >> 8;
    };

    if (!features.has_alpha) {
        Bitmap8 gray;
        gray.width = w;
        gray.height = h;
        gray.pixels.resize((size_t)w * h);
        for (size_t i = 0; i < gray.pixels.size(); ++i) gray.pixels[i] = (uint8_t)luma(rgba + i * 4);
        WebPFree(rgba);
        std::vector<uint8_t> jpeg;
        if (!encodeJpegGray(gray, kJpegQuality, &jpeg)) return nullptr;
        return fz_new_buffer_from_copied_data(ctx, jpeg.data(), jpeg.size());
    }

    // Gray + alpha PNG. MuPDF pixmaps with alpha hold premultiplied values.
    fz_pixmap* pix = nullptr;
    fz_buffer* out = nullptr;
    fz_var(pix);
    fz_var(out);
    fz_try(ctx) {
        pix = fz_new_pixmap(ctx, fz_device_gray(ctx), w, h, nullptr, 1);
        unsigned char* samples = fz_pixmap_samples(ctx, pix);
        const int stride = fz_pixmap_stride(ctx, pix);
        for (int y = 0; y < h; ++y) {
            unsigned char* row = samples + (size_t)y * stride;
            const uint8_t* src = rgba + (size_t)y * w * 4;
            for (int x = 0; x < w; ++x) {
                const unsigned a = src[x * 4 + 3];
                row[x * 2] = (unsigned char)((luma(src + x * 4) * a + 127) / 255);
                row[x * 2 + 1] = (unsigned char)a;
            }
        }
        out = fz_new_buffer_from_pixmap_as_png(ctx, pix, fz_default_color_params);
    }
    fz_always(ctx) {
        fz_drop_pixmap(ctx, pix);
        WebPFree(rgba);
    }
    fz_catch(ctx) {
        out = nullptr;
    }
    return out;
}

bool isEpub(const std::filesystem::path& path) {
    return lowerExt(path.filename().u8string()) == "epub";
}

// Directory entries are listed, but reading one throws "cannot find entry".
bool isFileEntry(const char* name) {
    if (!name || !*name) return false;
    return name[std::strlen(name) - 1] != '/';
}

#if DOCUCRAFT_HAS_EPUB
// Spine documents go by media type, so some have no extension at all.
bool mayBeMarkup(const std::string& name) {
    const std::string ext = lowerExt(name);
    return ext == "xhtml" || ext == "html" || ext == "htm" || ext == "xml" || ext.empty();
}

bool hasNoteReference(const unsigned char* data, size_t len) {
    const std::string_view text(reinterpret_cast<const char*>(data), len);
    return text.find("noteref") != std::string_view::npos;
}

// The entry with its footnotes moved; nullptr when it stays as it is.
fz_buffer* rewriteFootnotes(fz_context* ctx, const unsigned char* data, size_t len,
                            EpubFootnoteStats* stats) {
    std::string xhtml;
    if (!rewriteEpubFootnotes(reinterpret_cast<const char*>(data), len, &xhtml, stats)) return nullptr;
    fz_buffer* out = nullptr;
    fz_var(out);
    // Caught here: an error must not longjmp past the std::string.
    fz_try(ctx) {
        out = fz_new_buffer_from_copied_data(ctx, reinterpret_cast<const unsigned char*>(xhtml.data()),
                                             xhtml.size());
    }
    fz_catch(ctx) {
        out = nullptr;
    }
    return out;
}
#endif

}  // namespace

fz_document* openMupdfDocument(fz_context* ctx, const std::filesystem::path& path, Logger* log) {
    if (!isEpub(path)) return fz_open_document(ctx, path.u8string().c_str());

    fz_archive* arch = nullptr;
    fz_buffer* copy = nullptr;
    fz_buffer* entry = nullptr;
    fz_buffer* converted = nullptr;
    fz_zip_writer* zip = nullptr;
    fz_stream* stm = nullptr;
    fz_document* doc = nullptr;
    int webp = 0;
    int reencoded = 0;
    int failed = 0;
    bool footnotes = false;
#if DOCUCRAFT_HAS_EPUB
    EpubFootnoteStats footnoteStats;
#endif
    fz_var(arch);
    fz_var(copy);
    fz_var(entry);
    fz_var(converted);
    fz_var(zip);
    fz_var(stm);
    fz_var(doc);
    fz_var(webp);
    fz_var(reencoded);
    fz_var(failed);
    fz_var(footnotes);
    fz_try(ctx) {
        arch = fz_open_zip_archive(ctx, path.u8string().c_str());
        const int count = fz_count_archive_entries(ctx, arch);
        for (int i = 0; i < count && (webp == 0 || !footnotes); ++i) {
            if (currentJobCancelled()) fz_throw(ctx, FZ_ERROR_ABORT, "cancelled");
            const char* name = fz_list_archive_entry(ctx, arch, i);
            if (!isFileEntry(name)) continue;
            if (webp == 0 && mayBePicture(name) && entryIsWebp(ctx, arch, name)) ++webp;
#if DOCUCRAFT_HAS_EPUB
            if (!footnotes && mayBeMarkup(name)) {
                entry = fz_read_archive_entry(ctx, arch, name);
                unsigned char* data = nullptr;
                const size_t len = fz_buffer_storage(ctx, entry, &data);
                footnotes = hasNoteReference(data, len);
                fz_drop_buffer(ctx, entry);
                entry = nullptr;
            }
#endif
        }
        if (webp == 0 && !footnotes) {
            doc = fz_open_document(ctx, path.u8string().c_str());
        } else {
            copy = fz_new_buffer(ctx, 1 << 20);
            zip = fz_new_zip_writer_with_output(ctx, fz_new_output_with_buffer(ctx, copy));
            for (int i = 0; i < count; ++i) {
                if (currentJobCancelled()) fz_throw(ctx, FZ_ERROR_ABORT, "cancelled");
                const char* name = fz_list_archive_entry(ctx, arch, i);
                if (!isFileEntry(name)) continue;
                entry = fz_read_archive_entry(ctx, arch, name);
                unsigned char* data = nullptr;
                const size_t len = fz_buffer_storage(ctx, entry, &data);
                fz_buffer* write = entry;
                if (isWebpBytes(data, len)) {
                    converted = reencodeWebp(ctx, data, len);
                    if (converted) {
                        write = converted;
                        ++reencoded;
                    } else {
                        ++failed;
                    }
                }
#if DOCUCRAFT_HAS_EPUB
                else if (mayBeMarkup(name) && hasNoteReference(data, len)) {
                    converted = rewriteFootnotes(ctx, data, len, &footnoteStats);
                    if (converted) write = converted;
                }
#endif
                // Stored: the copy only lives until the document closes, and
                // deflating it would add to every open.
                fz_write_zip_entry(ctx, zip, name, write, 0);
                fz_drop_buffer(ctx, converted);
                converted = nullptr;
                fz_drop_buffer(ctx, entry);
                entry = nullptr;
            }
            fz_close_zip_writer(ctx, zip);
            stm = fz_open_buffer(ctx, copy);
            doc = fz_open_document_with_stream(ctx, "application/epub+zip", stm);
        }
    }
    fz_always(ctx) {
        fz_drop_stream(ctx, stm);
        fz_drop_zip_writer(ctx, zip);
        fz_drop_buffer(ctx, converted);
        fz_drop_buffer(ctx, entry);
        fz_drop_buffer(ctx, copy);
        fz_drop_archive(ctx, arch);
    }
    fz_catch(ctx) {
        fz_rethrow(ctx);
    }
    if (webp > 0 && log) {
        char msg[160];
        std::snprintf(msg, sizeof(msg), "epub webp: %d pictures re-encoded, %d undecodable",
                      reencoded, failed);
        log->log(LogLevel::Info, "epub-webp", msg);
    }
#if DOCUCRAFT_HAS_EPUB
    if (footnotes && log) {
        char msg[120];
        std::snprintf(msg, sizeof(msg), "footnotes: %d moved, %d unresolved references, %d orphans",
                      footnoteStats.moved, footnoteStats.unresolved, footnoteStats.orphans);
        log->log(LogLevel::Info, "epub-webp", msg);
    }
#endif
    return doc;
}

}  // namespace docucraft
