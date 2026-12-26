#include <jni.h>
#include <android/bitmap.h>
#include <docucraft/api.h>
#include "render/preview_request.h"
#include "parser/palmdb.h"
#if DOCUCRAFT_PREVIEW_TRACE
#include <android/log.h>
#endif
#include <limits>
#include <memory>
#include <string>
#include <vector>

namespace {
#if DOCUCRAFT_PREVIEW_TRACE
void tracePreview(const char* job, const char* event) {
    __android_log_print(ANDROID_LOG_DEBUG, "DocuCraftPreview", "job=%.8s %s", job, event);
}
#else
constexpr docucraft::PreviewTrace tracePreview = nullptr;
#endif

// JNI's modified UTF-8 represents supplementary characters as two surrogate
// sequences. Filesystem paths and the JSON parser require standard UTF-8.
std::string utf8(JNIEnv* env, jstring str) {
    if (!str || env->ExceptionCheck()) return {};
    const jsize n = env->GetStringLength(str);
    std::string out;
    out.reserve(static_cast<size_t>(n) * 3);
    const jchar* p = env->GetStringChars(str, nullptr);
    if (!p) return {};
    for (jsize i = 0; i < n; ++i) {
        unsigned c = p[i];
        if (c >= 0xd800 && c <= 0xdbff && i + 1 < n && p[i+1] >= 0xdc00 && p[i+1] <= 0xdfff) {
            c = 0x10000 + ((c - 0xd800) << 10) + (p[++i] - 0xdc00);
        } else if (!c || (c >= 0xd800 && c <= 0xdfff)) c = 0xfffd;
        if (c < 128) out += char(c);
        else {
            if (c >= 0x10000) {
                out += char(0xf0 | (c >> 18));
                out += char(0x80 | ((c >> 12) & 63));
            } else if (c >= 0x800) out += char(0xe0 | (c >> 12));
            if (c >= 0x800) out += char(0x80 | ((c >> 6) & 63));
            else out += char(0xc0 | (c >> 6));
            out += char(0x80 | (c & 63));
        }
    }
    env->ReleaseStringChars(str, p);
    return out;
}

struct Progress {
    JavaVM* vm;
    jobject sink;
    jmethodID method;
};

void forward(const char* job, int stage, int pct, void* user) {
    const auto& cb = *static_cast<Progress*>(user);
    JNIEnv* env = nullptr;
    const bool attach = cb.vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_EDETACHED;
    if (attach && cb.vm->AttachCurrentThread(&env, nullptr) != JNI_OK) return;
    if (!env) return;
    env->CallVoidMethod(cb.sink, cb.method, stage, pct);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        ink_cancel(job);
    }
    if (attach) cb.vm->DetachCurrentThread();
}

jint process(JNIEnv* env, jstring input, jstring output, jstring options, jstring job, jobject sink, bool extract) {
    try {
        const auto src = utf8(env, input), dst = utf8(env, output), json = utf8(env, options), id = utf8(env, job);
        if (env->ExceptionCheck()) return INK_ERR_INTERNAL;
        Progress cb{};
        if (sink) {
            if (env->GetJavaVM(&cb.vm) != JNI_OK) return INK_ERR_INTERNAL;
            auto cls = env->GetObjectClass(sink);
            if (!cls || !(cb.method = env->GetMethodID(cls, "on", "(II)V"))) return INK_ERR_INTERNAL;
            cb.sink = env->NewGlobalRef(sink);
            if (!cb.sink) return INK_ERR_INTERNAL;
        }
        auto callback = sink ? forward : nullptr;
        auto status = extract
            ? ink_extract(src.c_str(), json.c_str(), dst.c_str(), id.c_str(), callback, &cb, nullptr, nullptr)
            : ink_convert(src.c_str(), dst.c_str(), json.c_str(), id.c_str(), callback, &cb, nullptr, nullptr);
        if (cb.sink) env->DeleteGlobalRef(cb.sink);
        return status;
    } catch (...) { return INK_ERR_INTERNAL; }
}

class Pixels {
public:
    Pixels(JNIEnv* e, jobject bitmap) : env(e), target(bitmap) {
        if (bitmap && !env->ExceptionCheck() && AndroidBitmap_getInfo(e, bitmap, &info) == 0 &&
            info.format == ANDROID_BITMAP_FORMAT_RGBA_8888 && info.width && info.height &&
            info.width <= 16384 && info.height <= 16384 && info.stride >= 4 * info.width) {
            void* p = nullptr;
            if (AndroidBitmap_lockPixels(env, bitmap, &p) == 0) data = static_cast<uint8_t*>(p);
        }
    }
    ~Pixels() { if (data) AndroidBitmap_unlockPixels(env, target); }
    JNIEnv* env;
    jobject target;
    AndroidBitmapInfo info{};
    uint8_t* data = nullptr;
};

void fill(const Pixels& dst, const uint8_t* gray) {
    const int w = dst.info.width, h = dst.info.height;
    for (int y = 0; y < h; ++y) {
        auto row = dst.data + size_t(y) * dst.info.stride;
        for (int x = 0; x < w; ++x, row += 4) {
            row[0] = row[1] = row[2] = gray[size_t(y) * w + x];
            row[3] = 255;
        }
    }
}

enum class Sample { Text, Tone, Comic };
jint preview(JNIEnv* env, jobject bitmap, jstring options, Sample type, jstring locale = nullptr, int page = 0) {
    try {
        const auto json = utf8(env, options), lang = utf8(env, locale);
        Pixels dst(env, bitmap);
        if (!dst.data) return -INK_ERR_INVALID_OPTIONS;
        const int w = dst.info.width, h = dst.info.height;
        std::vector<uint8_t> gray(size_t(w) * h);
        int pages = 1;
        auto status = type == Sample::Text
            ? ink_preview_text(json.c_str(), lang.c_str(), w, h, gray.data(), w)
            : type == Sample::Tone
            ? ink_preview_pdf_tone(json.c_str(), w, h, gray.data(), w)
            : ink_preview_comic(json.c_str(), page, w, h, gray.data(), w, &pages);
        if (status != INK_OK) return -status;
        fill(dst, gray.data());
        return pages;
    } catch (...) { return -INK_ERR_INTERNAL; }
}

// Standard UTF-8 to a Java string. NewStringUTF expects modified UTF-8 and rejects 4-byte sequences.
jstring javaString(JNIEnv* env, const std::string& text) {
    std::u16string out;
    out.reserve(text.size());
    for (size_t i = 0; i < text.size();) {
        const unsigned char c = text[i];
        const int extra = c < 0x80 ? 0 : (c >> 5) == 6 ? 1 : (c >> 4) == 14 ? 2 : (c >> 3) == 30 ? 3 : -1;
        unsigned cp = extra == 0 ? c : extra == 1 ? c & 31 : extra == 2 ? c & 15 : c & 7;
        bool valid = extra >= 0 && i + extra < text.size();
        for (int k = 1; valid && k <= extra; ++k) {
            const unsigned char next = text[i + k];
            valid = (next >> 6) == 2;
            cp = (cp << 6) | (next & 63);
        }
        if (!valid || cp > 0x10ffff || (cp >= 0xd800 && cp <= 0xdfff)) {
            out += char16_t(0xfffd);
            ++i;
            continue;
        }
        if (cp >= 0x10000) {
            cp -= 0x10000;
            out += char16_t(0xd800 + (cp >> 10));
            out += char16_t(0xdc00 + (cp & 1023));
        } else out += char16_t(cp);
        i += extra + 1;
    }
    return env->NewString(reinterpret_cast<const jchar*>(out.data()), static_cast<jsize>(out.size()));
}

// Renders before locking the bitmap: parsing a large book must not hold the pixel lock.
jint previewPage(JNIEnv* env, jstring input, jstring options, jstring job, int unit, int page, jobject bitmap, jintArray fitted) {
    try {
        const auto src = utf8(env, input), json = utf8(env, options), id = utf8(env, job);
        AndroidBitmapInfo info{};
        if (env->ExceptionCheck() || !bitmap || AndroidBitmap_getInfo(env, bitmap, &info) != 0 ||
            !info.width || !info.height || info.width > 16384 || info.height > 16384) return -INK_ERR_INVALID_OPTIONS;
        const int w = info.width, h = info.height;
        std::vector<uint8_t> gray(size_t(w) * h, 255);
        int pages = 0;
        jint size[] = {w, h};
        const auto status = docucraft::previewPage(src.c_str(), json.c_str(), id.c_str(), unit, page, w, h,
                                                   gray.data(), w, &pages, tracePreview, size);
        if (status != INK_OK) return -status;
        if (fitted && env->GetArrayLength(fitted) >= 2) env->SetIntArrayRegion(fitted, 0, 2, size);
        Pixels dst(env, bitmap);
        if (!dst.data || int(dst.info.width) != w || int(dst.info.height) != h) return -INK_ERR_INVALID_OPTIONS;
        fill(dst, gray.data());
        return pages;
    } catch (...) { return -INK_ERR_INTERNAL; }
}

jbyteArray encode(JNIEnv* env, jobject bitmap, int setting, bool jpeg) {
    size_t size = 0;
    std::unique_ptr<uint8_t, decltype(&ink_free)> bytes(nullptr, ink_free);
    {
        Pixels src(env, bitmap);
        if (!src.data) return nullptr;
        const auto& i = src.info;
        bytes.reset(jpeg ? ink_jpeg_encode_rgba_gray(src.data, i.stride, i.width, i.height, setting, &size)
                         : ink_pwg_encode_rgba(src.data, i.stride, i.width, i.height, setting, &size));
    }
    if (!bytes || size > std::numeric_limits<jsize>::max()) return nullptr;
    auto result = env->NewByteArray(static_cast<jsize>(size));
    if (result) env->SetByteArrayRegion(result, 0, size, reinterpret_cast<const jbyte*>(bytes.get()));
    return result;
}
}

extern "C" {
JNIEXPORT jboolean JNICALL Java_me_laumss_docucraft_PrintLayoutModule_hasOcr(JNIEnv*, jobject) {
#if DOCUCRAFT_HAS_OCR
    return JNI_TRUE;
#else
    return JNI_FALSE;
#endif
}

JNIEXPORT jint JNICALL Java_me_laumss_docucraft_convert_DocConverter_nativeConvert(
    JNIEnv* e, jobject, jstring in, jstring out, jstring opts, jstring id, jobject cb) {
    return process(e, in, out, opts, id, cb, false);
}
JNIEXPORT jint JNICALL Java_me_laumss_docucraft_convert_DocConverter_nativeExtract(
    JNIEnv* e, jobject, jstring in, jstring out, jstring opts, jstring id, jobject cb) {
    return process(e, in, out, opts, id, cb, true);
}
JNIEXPORT jbyteArray JNICALL Java_me_laumss_docucraft_convert_DocConverter_nativeMobiCover(
    JNIEnv* e, jobject, jstring path) {
    try {
        const auto bytes = docucraft::readMobiCover(utf8(e, path));
        if (bytes.empty() || e->ExceptionCheck()) return nullptr;
        const auto size = static_cast<jsize>(bytes.size());
        auto out = e->NewByteArray(size);
        if (out) e->SetByteArrayRegion(out, 0, size, reinterpret_cast<const jbyte*>(bytes.data()));
        return out;
    } catch (...) { return nullptr; }
}
JNIEXPORT jint JNICALL Java_me_laumss_docucraft_convert_DocConverter_nativeDetectMode(
    JNIEnv* e, jobject, jstring path, jstring job) {
    try {
        int comic = 0;
        const auto status = ink_detect_mobi_mode(utf8(e, path).c_str(), utf8(e, job).c_str(), &comic);
        return status == INK_OK ? comic : -status;
    } catch (...) { return -INK_ERR_INTERNAL; }
}
JNIEXPORT void JNICALL Java_me_laumss_docucraft_convert_DocConverter_nativeCancel(JNIEnv* e, jobject, jstring job) {
    try { ink_cancel(utf8(e, job).c_str()); }
    catch (...) { e->ThrowNew(e->FindClass("java/lang/IllegalStateException"), "cancel failed"); }
}
JNIEXPORT jstring JNICALL Java_me_laumss_docucraft_convert_DocConverter_nativeVersion(JNIEnv* e, jobject) {
    return e->NewStringUTF(ink_version());
}
JNIEXPORT jfloatArray JNICALL Java_me_laumss_docucraft_convert_DocConverter_pdfTextBoxes(
    JNIEnv* e, jobject, jstring path, jint page) {
    int n = 0;
    try {
        std::unique_ptr<float, decltype(&ink_free)> data(ink_pdf_text_boxes(utf8(e, path).c_str(), page, &n), ink_free);
        if (!data || n < 0 || n > std::numeric_limits<jsize>::max() / 4) n = 0;
        auto result = e->NewFloatArray(4 * n);
        if (n && result) e->SetFloatArrayRegion(result, 0, 4 * n, data.get());
        return result;
    } catch (...) { return e->NewFloatArray(0); }
}
JNIEXPORT jint JNICALL Java_me_laumss_docucraft_convert_DocConverter_nativePreviewText(
    JNIEnv* e, jobject, jstring opts, jstring locale, jobject bitmap) {
    return preview(e, bitmap, opts, Sample::Text, locale);
}
JNIEXPORT jint JNICALL Java_me_laumss_docucraft_convert_DocConverter_nativePreviewPdfTone(
    JNIEnv* e, jobject, jstring opts, jobject bitmap) {
    return preview(e, bitmap, opts, Sample::Tone);
}
JNIEXPORT jint JNICALL Java_me_laumss_docucraft_convert_DocConverter_nativePreviewComic(
    JNIEnv* e, jobject, jstring opts, jint page, jobject bitmap) {
    return preview(e, bitmap, opts, Sample::Comic, nullptr, page);
}
JNIEXPORT jstring JNICALL Java_me_laumss_docucraft_convert_DocConverter_nativePreviewOutline(
        JNIEnv* e, jobject, jstring input, jstring opts, jstring job) {
    ink_status_t status = INK_ERR_INTERNAL;
    try {
        const auto src = utf8(e, input), json = utf8(e, opts), id = utf8(e, job);
        if (e->ExceptionCheck()) return nullptr;
        char* out = nullptr;
        status = docucraft::previewOutline(src.c_str(), json.c_str(), id.c_str(), &out, tracePreview);
        std::unique_ptr<char, decltype(&ink_free)> owned(out, ink_free);
        if (status == INK_OK && owned) return javaString(e, owned.get());
        if (status == INK_OK) status = INK_ERR_INTERNAL;
    } catch (...) { status = INK_ERR_INTERNAL; }
    return javaString(e, "{\"error\":" + std::to_string(status) + "}");
}
JNIEXPORT jint JNICALL Java_me_laumss_docucraft_convert_DocConverter_nativePreviewPage(
        JNIEnv* e, jobject, jstring input, jstring opts, jstring job, jint unit, jint page, jobject bitmap, jintArray fitted) {
    return previewPage(e, input, opts, job, unit, page, bitmap, fitted);
}
JNIEXPORT void JNICALL Java_me_laumss_docucraft_convert_DocConverter_nativePreviewRelease(JNIEnv*, jobject) {
    ink_preview_release();
}
JNIEXPORT jint JNICALL Java_me_laumss_docucraft_print_PdfAnnotationExporter_nativeExportAnnotations(
    JNIEnv* e, jobject, jstring input, jstring output, jstring packet, jstring author,
    jfloat opacity, jint a, jint b, jint c) {
    try {
        const int colors[] = {a,b,c};
        return ink_export_pdf_annotations_mapped(utf8(e,input).c_str(), utf8(e,output).c_str(),
            utf8(e,packet).c_str(), utf8(e,author).c_str(), opacity, colors, nullptr, nullptr);
    } catch (...) { return INK_ERR_INTERNAL; }
}
JNIEXPORT jbyteArray JNICALL Java_me_laumss_docucraft_print_PwgRasterEncoder_nativeEncodeStrip(
    JNIEnv* e, jobject, jobject bitmap, jboolean color) {
    return encode(e, bitmap, color, false);
}
JNIEXPORT jbyteArray JNICALL Java_me_laumss_docucraft_grid_ThumbnailCodec_nativeEncodeGrayJpeg(
    JNIEnv* e, jobject, jobject bitmap, jint quality) {
    return encode(e, bitmap, quality, true);
}
}
