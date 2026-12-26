#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <dwrite.h>
#include <shlobj.h>
#include <wrl/client.h>

#include "font_discovery.h"
#include "util/staging_area.h"

#include <cstdio>
#include <filesystem>
#include <fstream>
#include <vector>

namespace cli {
namespace {
namespace fs = std::filesystem;
using Microsoft::WRL::ComPtr;

std::string utf8(const std::wstring& text) {
    return fs::path(text).u8string();
}

ComPtr<IDWriteFontCollection> collection() {
    ComPtr<IDWriteFactory> factory;
    ComPtr<IDWriteFontCollection> fonts;
    if (SUCCEEDED(DWriteCreateFactory(DWRITE_FACTORY_TYPE_SHARED,
            __uuidof(IDWriteFactory), reinterpret_cast<IUnknown**>(factory.GetAddressOf()))))
        factory->GetSystemFontCollection(&fonts, TRUE);
    return fonts;
}

std::string nameAt(IDWriteLocalizedStrings* names, UINT32 index = 0) {
    UINT32 size = 0;
    if (!names || FAILED(names->GetStringLength(index, &size))) return {};
    std::wstring text(size + 1, L'\0');
    if (FAILED(names->GetString(index, text.data(), size + 1))) return {};
    text.resize(size);
    return utf8(text);
}

ComPtr<IDWriteLocalizedStrings> namesFor(IDWriteFont* font, DWRITE_INFORMATIONAL_STRING_ID kind) {
    ComPtr<IDWriteLocalizedStrings> names;
    BOOL found = FALSE;
    font->GetInformationalStrings(kind, &names, &found);
    return names;
}

ComPtr<IDWriteFont> lookup(IDWriteFontCollection* fonts, const std::string& name) {
    if (!fonts) return {};
    UINT32 index = 0;
    BOOL found = FALSE;
    fonts->FindFamilyName(fs::u8path(name).c_str(), &index, &found);
    if (found) {
        ComPtr<IDWriteFontFamily> family;
        ComPtr<IDWriteFont> font;
        if (SUCCEEDED(fonts->GetFontFamily(index, &family)))
            family->GetFirstMatchingFont(DWRITE_FONT_WEIGHT_REGULAR, DWRITE_FONT_STRETCH_NORMAL,
                                         DWRITE_FONT_STYLE_NORMAL, &font);
        if (font) return font;
    }
    // Some font managers register only the full name or the PostScript name.
    const auto query = lower(name);
    for (UINT32 i = 0; i < fonts->GetFontFamilyCount(); ++i) {
        ComPtr<IDWriteFontFamily> family;
        if (FAILED(fonts->GetFontFamily(i, &family))) continue;
        for (UINT32 j = 0; j < family->GetFontCount(); ++j) {
            ComPtr<IDWriteFont> font;
            if (FAILED(family->GetFont(j, &font))) continue;
            for (auto kind : {DWRITE_INFORMATIONAL_STRING_FULL_NAME, DWRITE_INFORMATIONAL_STRING_POSTSCRIPT_NAME}) {
                const auto ids = namesFor(font.Get(), kind);
                for (UINT32 k = 0; ids && k < ids->GetCount(); ++k)
                    if (lower(nameAt(ids.Get(), k)) == query) return font;
            }
        }
    }
    return {};
}

std::string directWrite(IDWriteFont* font, std::vector<uint8_t>* bytes) {
    ComPtr<IDWriteFontFace> face;
    if (!font || FAILED(font->CreateFontFace(&face))) return {};
    UINT32 count = 0;
    if (FAILED(face->GetFiles(&count, nullptr)) || count != 1) return {};
    ComPtr<IDWriteFontFile> file;
    if (FAILED(face->GetFiles(&count, file.GetAddressOf()))) return {};
    const void* key = nullptr;
    UINT32 keySize = 0;
    ComPtr<IDWriteFontFileLoader> loader;
    if (FAILED(file->GetReferenceKey(&key, &keySize)) || FAILED(file->GetLoader(&loader))) return {};
    ComPtr<IDWriteLocalFontFileLoader> local;
    UINT32 len = 0;
    if (SUCCEEDED(loader.As(&local)) && SUCCEEDED(local->GetFilePathLengthFromKey(key, keySize, &len))) {
        std::wstring path(len + 1, L'\0');
        if (SUCCEEDED(local->GetFilePathFromKey(key, keySize, path.data(), len + 1))) {
            path.resize(len);
            return utf8(path);
        }
    }
    // Read the complete stream, including shaping tables, for in-memory faces.
    if (!bytes) return {};
    ComPtr<IDWriteFontFileStream> stream;
    UINT64 length = 0;
    if (FAILED(loader->CreateStreamFromKey(key, keySize, &stream)) ||
        FAILED(stream->GetFileSize(&length)) || !length || length > (256u << 20)) return {};
    const void* data = nullptr;
    void* token = nullptr;
    if (SUCCEEDED(stream->ReadFileFragment(&data, 0, length, &token))) {
        const auto* first = static_cast<const uint8_t*>(data);
        bytes->assign(first, first + length);
        stream->ReleaseFileFragment(token);
    }
    return {};
}

std::string registryFile(const std::string& family) {
    wchar_t directory[MAX_PATH]{};
    if (FAILED(SHGetFolderPathW(nullptr, CSIDL_FONTS, nullptr, 0, directory))) return {};
    const auto query = lower(family);
    const auto key = L"SOFTWARE\\Microsoft\\Windows NT\\CurrentVersion\\Fonts";
    for (HKEY root : {HKEY_CURRENT_USER, HKEY_LOCAL_MACHINE}) {
        HKEY fonts;
        if (RegOpenKeyExW(root, key, 0, KEY_READ, &fonts) != ERROR_SUCCESS) continue;
        std::string best;
        for (DWORD i = 0;; ++i) {
            wchar_t name[512]{}, data[2048]{};
            DWORD n = 512, length = sizeof(data) - sizeof(wchar_t), type = 0;
            LONG rc = RegEnumValueW(fonts, i, name, &n, nullptr, &type,
                                    reinterpret_cast<BYTE*>(data), &length);
            if (rc == ERROR_MORE_DATA) continue;
            if (rc != ERROR_SUCCESS) break;
            if (type != REG_SZ) continue;
            const auto entry = lower(utf8(name));
            if (entry.find(query) == std::string::npos) continue;
            const auto path = fs::path(directory) / data;
            std::error_code ec;
            if (!fs::is_regular_file(path, ec)) continue;
            if (best.empty()) best = path.u8string();
            if (entry == query || entry.rfind(query + " (", 0) == 0 ||
                entry.rfind(query + " regular ", 0) == 0) {
                best = path.u8string();
                break;
            }
        }
        RegCloseKey(fonts);
        if (!best.empty()) return best;
    }
    return {};
}

struct GdiQuery {
    std::string filter;
    std::wstring match;
    bool list;
};

int CALLBACK enumerate(const LOGFONTW* font, const TEXTMETRICW*, DWORD, LPARAM value) {
    auto& query = *reinterpret_cast<GdiQuery*>(value);
    const std::string name = utf8(font->lfFaceName);
    if (query.list) {
        if (lower(name).find(query.filter) != std::string::npos) std::puts(name.c_str());
    } else if (!name.empty() && name[0] != '@') {
        const auto key = lower(name);
        if (key == query.filter) {
            query.match = font->lfFaceName;
            return 0;
        }
        if (query.match.empty() && key.find(query.filter) != std::string::npos)
            query.match = font->lfFaceName;
    }
    return 1;
}

std::vector<uint8_t> gdi(const std::string& family, bool list) {
    GdiQuery query{lower(family), {}, list};
    HDC dc = GetDC(nullptr);
    if (!dc) return {};
    EnumFontFamiliesW(dc, nullptr, enumerate, reinterpret_cast<LPARAM>(&query));
    std::vector<uint8_t> data;
    if (!query.match.empty()) {
        HFONT font = CreateFontW(48, 0, 0, 0, FW_NORMAL, FALSE, FALSE, FALSE, DEFAULT_CHARSET,
                                 OUT_TT_PRECIS, CLIP_DEFAULT_PRECIS, DEFAULT_QUALITY,
                                 DEFAULT_PITCH | FF_DONTCARE, query.match.c_str());
        if (font) {
            auto old = SelectObject(dc, font);
            DWORD size = GetFontData(dc, 0, 0, nullptr, 0);
            if (size && size <= (256u << 20)) {
                data.resize(size);
                if (GetFontData(dc, 0, 0, data.data(), size) != size) data.clear();
            }
            SelectObject(dc, old);
            DeleteObject(font);
        }
    }
    ReleaseDC(nullptr, dc);
    return data;
}

// Process-local files let previews and conversion share one options mapping.
// They disappear at CLI exit and never shadow a subsequently installed face.
std::string temporaryFont(const std::vector<uint8_t>& data) {
    static docucraft::StagingArea area;
    if (data.empty() || !area.create(fs::temp_directory_path())) return {};
    const auto path = area.dir / "primary.ttf";
    std::ofstream out(path, std::ios::binary);
    out.write(reinterpret_cast<const char*>(data.data()), data.size());
    out.close();
    return out ? path.u8string() : "";
}
}  // namespace

std::string fontFile(const std::string& family, bool allowMemory) {
    static auto fonts = collection();
    auto font = lookup(fonts.Get(), family);
    std::vector<uint8_t> bytes;
    auto path = directWrite(font.Get(), allowMemory ? &bytes : nullptr);
    if (path.empty() && bytes.empty()) path = registryFile(family);
    if (!path.empty() || !allowMemory) return path;
    return temporaryFont(bytes.empty() ? gdi(family, false) : bytes);
}

int listFonts(const std::string& filter, bool useGdi) {
    if (useGdi) {
        gdi(filter, true);
        return 0;
    }
    const auto fonts = collection();
    if (!fonts) return 1;
    const auto query = lower(filter);
    std::printf("Total font families: %u\n", fonts->GetFontFamilyCount());
    for (UINT32 i = 0; i < fonts->GetFontFamilyCount(); ++i) {
        ComPtr<IDWriteFontFamily> family;
        if (FAILED(fonts->GetFontFamily(i, &family))) continue;
        ComPtr<IDWriteLocalizedStrings> names;
        family->GetFamilyNames(&names);
        const auto label = nameAt(names.Get());
        bool show = lower(label).find(query) != std::string::npos;
        std::string rows;
        for (UINT32 j = 0; j < family->GetFontCount(); ++j) {
            ComPtr<IDWriteFont> font;
            if (FAILED(family->GetFont(j, &font))) continue;
            const auto full = nameAt(namesFor(font.Get(), DWRITE_INFORMATIONAL_STRING_FULL_NAME).Get());
            const auto ps = nameAt(namesFor(font.Get(), DWRITE_INFORMATIONAL_STRING_POSTSCRIPT_NAME).Get());
            show |= lower(full).find(query) != std::string::npos || lower(ps).find(query) != std::string::npos;
            rows += "  [" + std::to_string(j) + "] full='" + full + "' ps='" + ps + "' weight=" +
                    std::to_string(font->GetWeight()) + "\n";
        }
        if (show) std::printf("Family: %s\n%s", label.c_str(), rows.c_str());
    }
    return 0;
}
}  // namespace cli
