#include "localsend_client.h"
#include <algorithm>
#ifdef _WIN32
#include <winsock2.h>
#include <ws2tcpip.h>
#include <iphlpapi.h>
#include <winhttp.h>
#include <bcrypt.h>
#include <atomic>
#include <future>
#include <set>
#endif

namespace desktop {
json prepareUpload(const LocalPeer& peer, const std::string& identity, const std::string& filename,
                   uint64_t size, const std::string& hash) {
    auto id = "file-" + identity.substr(0, 8);
    json info{
        {"alias", "Hardcopy GUI"}, {"version", "2.0"}, {"deviceModel", "Windows"},
        {"deviceType", "desktop"}, {"fingerprint", identity}, {"port", 53317},
        {"protocol", peer.useTls ? "https" : "http"}, {"download", false}
    };
    json file{
        {"id", id}, {"fileName", filename}, {"size", size}, {"hash", hash}, {"sha256", hash},
        {"fileType", extension(filename) == ".pdf" ? "application/pdf" : "application/octet-stream"}
    };
    return {{"info", info}, {"files", {{id, file}}}};
}

static std::string encode(const std::string& raw) {
    constexpr char digits[] = "0123456789ABCDEF";
    std::string result;
    for (unsigned char c : raw) {
        if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') ||
            c == '-' || c == '_' || c == '.' || c == '~') result += c;
        else {
            result += '%';
            result += digits[c >> 4];
            result += digits[c & 15];
        }
    }
    return result;
}

std::string uploadPath(const std::string& response, const std::string& id) {
    auto body = json::parse(response, nullptr, false);
    if (!body.is_object() || !body["sessionId"].is_string() || !body["files"].is_object() ||
        !body["files"][id].is_string()) return {};
    auto session = body["sessionId"].get<std::string>();
    auto token = body["files"][id].get<std::string>();
    if (session.find_first_not_of(" \r\n\t") == std::string::npos ||
        token.find_first_not_of(" \r\n\t") == std::string::npos) return {};
    return "/api/localsend/v2/upload?sessionId=" + encode(session) +
           "&fileId=" + encode(id) + "&token=" + encode(token);
}

#ifdef _WIN32
namespace {
void require(bool ok, const char* message) {
    if (!ok) throw std::runtime_error(message);
}

struct Internet {
    HINTERNET value;
    ~Internet() { if (value) WinHttpCloseHandle(value); }
};

struct Digest {
    BCRYPT_ALG_HANDLE algorithm = nullptr;
    BCRYPT_HASH_HANDLE state = nullptr;
    ~Digest() {
        if (state) BCryptDestroyHash(state);
        if (algorithm) BCryptCloseAlgorithmProvider(algorithm, 0);
    }
    void append(unsigned char* data, DWORD bytes) {
        if (!state) {
            require(BCryptOpenAlgorithmProvider(&algorithm, BCRYPT_SHA256_ALGORITHM, nullptr, 0) >= 0 &&
                    BCryptCreateHash(algorithm, &state, nullptr, 0, nullptr, 0, 0) >= 0,
                    "Cannot initialize SHA-256");
        }
        require(BCryptHashData(state, data, bytes, 0) >= 0, "Cannot hash data");
    }
    std::string finish() {
        unsigned char digest[32];
        require(BCryptFinishHash(state, digest, sizeof(digest), 0) >= 0, "Cannot finish SHA-256");
        return hex(digest, sizeof(digest));
    }
};

struct Document {
    HANDLE file;
    DWORD size = 0;
    ~Document() { if (file != INVALID_HANDLE_VALUE) CloseHandle(file); }
    template<class Consumer> void stream(Consumer consume) {
        require(SetFilePointerEx(file, {}, nullptr, FILE_BEGIN), "Cannot seek document");
        std::vector<unsigned char> bytes(65536);
        for (DWORD left = size; left > 0;) {
            DWORD n;
            require(ReadFile(file, bytes.data(), std::min<DWORD>(left, bytes.size()), &n, nullptr)
                    && n, "Cannot read document");
            consume(bytes.data(), n);
            left -= n;
        }
    }
};

std::string request(const LocalPeer& peer, const std::string& path, int timeout,
                    const std::string& body = {}, Document* file = nullptr) {
    require(!peer.ip.empty() && peer.port > 0 && peer.port <= 65535, "Invalid device address");
    Internet session{WinHttpOpen(L"DocuCraft", WINHTTP_ACCESS_TYPE_NO_PROXY, nullptr, nullptr, 0)};
    require(session.value && WinHttpSetTimeouts(session.value, timeout, timeout, timeout, timeout),
            "Cannot initialize WinHTTP");
    Internet connection{WinHttpConnect(session.value, fs::u8path(peer.ip).c_str(), peer.port, 0)};
    require(connection.value, "Cannot connect to device");
    DWORD flags = (peer.useTls ? WINHTTP_FLAG_SECURE : 0) | WINHTTP_FLAG_ESCAPE_DISABLE;
    Internet req{WinHttpOpenRequest(connection.value, file || !body.empty() ? L"POST" : L"GET",
                  fs::u8path(path).c_str(), nullptr, nullptr, nullptr, flags)};
    require(req.value, "Cannot initialize request");
    DWORD disable = WINHTTP_DISABLE_REDIRECTS;
    require(WinHttpSetOption(req.value, WINHTTP_OPTION_DISABLE_FEATURE, &disable, sizeof disable),
            "Cannot disable redirects");
    if (peer.useTls) {
        // LocalSend v2 devices use self-signed certificates.
        DWORD options = SECURITY_FLAG_IGNORE_UNKNOWN_CA | SECURITY_FLAG_IGNORE_CERT_CN_INVALID |
                        SECURITY_FLAG_IGNORE_CERT_DATE_INVALID | SECURITY_FLAG_IGNORE_CERT_WRONG_USAGE;
        require(WinHttpSetOption(req.value, WINHTTP_OPTION_SECURITY_FLAGS, &options, sizeof options),
                "Cannot configure LocalSend TLS");
    }
    LPCWSTR headers = file ? L"Content-Type: application/octet-stream\r\n" :
                      body.empty() ? nullptr : L"Content-Type: application/json; charset=utf-8\r\n";
    require(WinHttpSendRequest(req.value, headers, headers ? DWORD(-1) : 0,
                body.empty() ? nullptr : const_cast<char*>(body.data()), DWORD(body.size()),
                file ? file->size : DWORD(body.size()), 0), "Device unavailable");
    if (file) file->stream([&](unsigned char* data, DWORD size) {
        DWORD sent;
        require(WinHttpWriteData(req.value, data, size, &sent) && sent == size, "Upload interrupted");
    });
    DWORD status, n = sizeof status;
    require(WinHttpReceiveResponse(req.value, nullptr) && WinHttpQueryHeaders(req.value,
                WINHTTP_QUERY_STATUS_CODE | WINHTTP_QUERY_FLAG_NUMBER, nullptr, &status, &n, nullptr),
            "Device did not respond");
    if (status < 200 || status >= 300)
        throw std::runtime_error("Device rejected request (HTTP " + std::to_string(status) + ")");
    if (file) return {};
    std::string result;
    char chunk[4096];
    for (;;) {
        require(WinHttpReadData(req.value, chunk, sizeof chunk, &n), "Incomplete device response");
        if (!n) return result;
        result.append(chunk, n);
        require(result.size() <= 1024 * 1024, "Device response too large");
    }
}

std::vector<std::string> neighbours() {
    std::set<unsigned> networks;
    ULONG size = 0;
    GetAdaptersInfo(nullptr, &size);
    if (!size) return {};
    std::vector<unsigned char> buffer(size);
    auto adapters = reinterpret_cast<IP_ADAPTER_INFO*>(buffer.data());
    require(GetAdaptersInfo(adapters, &size) == NO_ERROR, "Cannot read adapters");
    for (auto nic = adapters; nic; nic = nic->Next) {
        std::string gateway = nic->GatewayList.IpAddress.String;
        if (gateway.empty() || gateway == "0.0.0.0") continue;
        for (auto entry = &nic->IpAddressList; entry; entry = entry->Next) {
            in_addr ip;
            if (inet_pton(AF_INET, entry->IpAddress.String, &ip) != 1) continue;
            unsigned addr = ntohl(ip.s_addr);
            if ((addr >> 24) == 10 || (addr >> 16) == 0xc0a8 || (addr >> 20) == 0xac1)
                networks.insert(addr >> 8);
        }
    }
    size = 0;
    GetIpNetTable(nullptr, &size, FALSE);
    if (!size) return {};
    buffer.resize(size);
    auto table = reinterpret_cast<MIB_IPNETTABLE*>(buffer.data());
    require(GetIpNetTable(table, &size, FALSE) == NO_ERROR, "Cannot read network neighbours");
    std::set<std::string> targets;
    for (DWORD i = 0; i < table->dwNumEntries; ++i) {
        DWORD ip = table->table[i].dwAddr;
        if (!networks.count(ntohl(ip) >> 8) || (ntohl(ip) & 255) == 255) continue;
        char address[INET_ADDRSTRLEN];
        if (inet_ntop(AF_INET, &ip, address, sizeof(address))) targets.insert(address);
    }
    return {targets.begin(), targets.end()};
}
}

LocalPeer probe(const std::string& ip, int port) {
    std::string error;
    for (bool secure : {true, false}) {
        try {
            LocalPeer peer{"", ip, "", port, secure};
            auto body = json::parse(request(peer, "/api/localsend/v2/info", 650));
            peer.alias = body.value("alias", "LocalSend device");
            peer.fingerprint = body.value("fingerprint", "");
            peer.port = body.value("port", port);
            peer.useTls = body.value("protocol", secure ? "https" : "http") != "http";
            require(!peer.fingerprint.empty() && peer.port > 0 && peer.port <= 65535,
                    "Invalid LocalSend identity");
            return peer;
        } catch (const std::exception& e) { error = e.what(); }
    }
    throw std::runtime_error(error);
}

std::vector<LocalPeer> scan() {
    std::vector<LocalPeer> result;
    std::set<std::string> seen;
    auto targets = neighbours();
    std::atomic_size_t index{0};
    std::mutex guard;
    std::vector<std::future<void>> workers;
    for (size_t i = 0; i < std::min<size_t>(12, targets.size()); ++i) {
        workers.emplace_back(std::async(std::launch::async, [&] {
            for (;;) {
                auto next = index.fetch_add(1);
                if (next >= targets.size()) return;
                try {
                    auto peer = probe(targets[next]);
                    std::lock_guard lock(guard);
                    if (seen.insert(peer.fingerprint).second) result.push_back(std::move(peer));
                } catch (const std::runtime_error&) { continue; }
            }
        }));
    }
    for (auto& work : workers) work.get();
    return result;
}

void sendFile(const LocalPeer& peer, const fs::path& path) {
    // Keep one read handle open without write sharing for both passes.
    Document file{CreateFileW(path.c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr,
                              OPEN_EXISTING, FILE_FLAG_SEQUENTIAL_SCAN, nullptr)};
    LARGE_INTEGER length{};
    require(file.file != INVALID_HANDLE_VALUE && GetFileSizeEx(file.file, &length) &&
            length.QuadPart > 0 && length.QuadPart < MAXDWORD, "Invalid document size or path");
    file.size = DWORD(length.QuadPart);
    wchar_t computer[MAX_COMPUTERNAME_LENGTH + 1];
    DWORD count = std::size(computer);
    require(GetComputerNameW(computer, &count), "Cannot read PC name");
    auto name = fs::path(computer).u8string() + "-hardcopy-gui";
    Digest sender, document;
    sender.append(reinterpret_cast<unsigned char*>(name.data()), DWORD(name.size()));
    file.stream([&](unsigned char* p, DWORD n) { document.append(p, n); });
    auto id = sender.finish();
    auto metadata = prepareUpload(peer, id, path.filename().u8string(), file.size, document.finish());
    auto grant = request(peer, "/api/localsend/v2/prepare-upload", 30000, metadata.dump());
    auto url = uploadPath(grant, "file-" + id.substr(0, 8));
    require(!url.empty(), "Device did not grant an upload session and token");
    request(peer, url, 120000, {}, &file);
}
#endif
}
