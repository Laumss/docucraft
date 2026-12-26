#include <winsock2.h>
#include <windows.h>
#include <netfw.h>
#include <shellapi.h>

#include "companion_server.h"
#include <algorithm>
#include <fstream>
#include <thread>

namespace desktop {
namespace {
struct Socket {
    SOCKET value = INVALID_SOCKET;
    ~Socket() { if (value != INVALID_SOCKET) closesocket(value); }
    int listenOn(int kind, int port, ListenScope scope) {
        value = socket(AF_INET, kind, 0);
        if (value == INVALID_SOCKET) return WSAGetLastError();
        sockaddr_in address{};
        address.sin_family = AF_INET;
        address.sin_addr.s_addr = htonl(scope == ListenScope::Loopback ? INADDR_LOOPBACK : INADDR_ANY);
        address.sin_port = htons(static_cast<u_short>(port));
        u_long yes = 1;
        if (!bind(value, reinterpret_cast<sockaddr*>(&address), sizeof address) &&
            !ioctlsocket(value, FIONBIO, &yes) &&
            (kind == SOCK_DGRAM || !listen(value, SOMAXCONN))) return 0;
        int error = WSAGetLastError();
        closesocket(value);
        value = INVALID_SOCKET;
        return error;
    }
    bool readable() const {
        fd_set set;
        FD_ZERO(&set);
        FD_SET(value, &set);
        timeval timeout{0, 200000};
        return select(0, &set, nullptr, nullptr, &timeout) > 0;
    }
};

void sendBytes(SOCKET socket, const char* p, size_t size) {
    while (size) {
        auto sent = send(socket, p, int(std::min<size_t>(size, 65536)), 0);
        if (sent <= 0) throw std::runtime_error("Disconnected");
        p += sent;
        size -= sent;
    }
}

void respond(SOCKET socket, const Reply& reply) {
    bool file = !reply.file.empty();
    std::ifstream input;
    std::string data;
    uint64_t bytes;
    if (file) {
        input.open(reply.file, std::ios::binary);
        if (!input) return respond(socket, {500, {{"message", "Cannot open result"}}});
        bytes = fs::file_size(reply.file);
    } else {
        data = reply.body.dump(-1, ' ', false, json::error_handler_t::replace);
        bytes = data.size();
    }
    std::string headers = "HTTP/1.1 " + std::to_string(reply.status) +
        (reply.status < 300 ? " OK" : " Error") + "\r\nConnection: close\r\nContent-Type: " +
        (file ? "application/octet-stream" : "application/json; charset=utf-8") +
        "\r\nContent-Length: " + std::to_string(bytes) + "\r\n\r\n";
    sendBytes(socket, headers.data(), headers.size());
    if (!file) return sendBytes(socket, data.data(), data.size());
    char buf[65536];
    while (bytes) {
        input.read(buf, std::min<uint64_t>(sizeof buf, bytes));
        if (!input.gcount()) return;
        sendBytes(socket, buf, input.gcount());
        bytes -= input.gcount();
    }
}

void serve(CompanionProtocol& api, SOCKET socket) {
    std::string pending;
    size_t offset;
    while ((offset = pending.find("\r\n\r\n")) == pending.npos) {
        char chunk[8192];
        auto n = recv(socket, chunk, sizeof chunk, 0);
        if (n <= 0) return;
        pending.append(chunk, n);
        if (pending.size() > 65536) return;
    }
    Request request{};
    if (!parseHeaders(pending.substr(0, offset), request))
        return respond(socket, {400, {{"message", "Invalid request"}}});
    offset += 4;
    auto read = [&](char* p, size_t count) -> size_t {
        if (offset < pending.size()) {
            auto n = pending.copy(p, count, offset);
            offset += n;
            return n;
        }
        return std::max(0, recv(socket, p, int(count), 0));
    };
    respond(socket, api.handle(request, read));
}
}

struct CompanionServer::Impl {
    CompanionProtocol& api;
    Socket tcp, udp;
    std::mutex mutex;
    std::set<SOCKET> clients;
    std::vector<std::thread> threads;
    Cancel stopping{false};
    bool winsock = false;

    explicit Impl(CompanionProtocol& handler) : api(handler) {}

    std::string start(ListenScope scope, int& tcpPort) {
        WSADATA data{};
        if (!winsock) winsock = WSAStartup(MAKEWORD(2, 2), &data) == 0;
        if (!winsock) return "Winsock unavailable";
        int port = companionPort;
        int error = tcp.listenOn(SOCK_STREAM, port, scope);
        if (error == WSAEACCES || error == WSAEADDRINUSE) {
            port = fallbackTcpPort;
            error = tcp.listenOn(SOCK_STREAM, port, scope);
        }
        if (error) {
            const auto ports = port == companionPort ? "53421" : "53421 or 43421";
            return "Cannot listen on TCP " + std::string(ports) + " (Windows error " +
                   std::to_string(error) + ").";
        }
        tcpPort = port;
        api.setTcpPort(port);

        for (int i = 0; i < 4; ++i) threads.emplace_back([this] { listenLoop(); });
        for (int i = 0; i < 2; ++i) threads.emplace_back([this] {
            while (api.processNext(runCli)) {}
        });
        const auto label = "TCP " + std::to_string(port);
        if (udp.listenOn(SOCK_DGRAM, companionPort, scope))
            return label + " only. UDP 53421 discovery unavailable.";
        threads.emplace_back([this] { discoveryLoop(); });
        return "Listening on " + label + " and UDP 53421";
    }

    void listenLoop() {
        while (!stopping) {
            if (!tcp.readable()) continue;
            Socket client{accept(tcp.value, nullptr, nullptr)};
            SOCKET socket = client.value;
            if (socket == INVALID_SOCKET) continue;
            u_long blocking = 0;
            DWORD timeout = 180000;
            if (ioctlsocket(socket, FIONBIO, &blocking)) continue;
            for (int option : {SO_RCVTIMEO, SO_SNDTIMEO})
                setsockopt(socket, SOL_SOCKET, option, reinterpret_cast<char*>(&timeout), sizeof timeout);
            {
                std::lock_guard lock(mutex);
                if (stopping) return;
                clients.insert(socket);
            }
            try {
                serve(api, socket);
            } catch (const std::exception&) {
                shutdown(socket, SD_BOTH);
            }
            std::lock_guard lock(mutex);
            clients.erase(socket);
        }
    }

    void discoveryLoop() {
        while (!stopping) {
            if (!udp.readable()) continue;
            char packet[256];
            sockaddr_in source{};
            int size = sizeof source;
            auto addr = reinterpret_cast<sockaddr*>(&source);
            auto n = recvfrom(udp.value, packet, sizeof packet, 0, addr, &size);
            if (n != int(sizeof discovery - 1) || std::memcmp(discovery, packet, n)) continue;
            auto body = api.info().dump();
            sendto(udp.value, body.data(), int(body.size()), 0, addr, size);
        }
    }

    ~Impl() {
        stopping = true;
        api.stop();
        {
            std::lock_guard lock(mutex);
            for (auto socket : clients) shutdown(socket, SD_BOTH);
        }
        for (auto& thread : threads) thread.join();
        for (auto s : {&tcp, &udp}) {
            if (s->value != INVALID_SOCKET) closesocket(s->value);
            s->value = INVALID_SOCKET;
        }
        if (winsock) WSACleanup();
    }
};

CompanionServer::CompanionServer(CompanionProtocol& api, ListenScope scope)
    : scope_(scope), impl_(std::make_unique<Impl>(api)) {
    retry();
}

void CompanionServer::retry() {
    // A failed TCP bind owns no sockets or worker threads. A live server must
    // never be restarted here, even if UDP discovery could not be opened.
    if (!tcpPort) status = impl_->start(scope_, tcpPort);
}
CompanionServer::~CompanionServer() = default;

namespace {
template<class T> struct Com {
    T* p = nullptr;
    ~Com() { if (p) p->Release(); }
};
struct Bstr {
    BSTR p = nullptr;
    Bstr() = default;
    explicit Bstr(const wchar_t* text) : p(SysAllocString(text)) {}
    ~Bstr() { SysFreeString(p); }
};

bool rule(INetFwRules* rules, int protocol, int port, bool change) {
    auto number = std::to_wstring(port);
    auto label = protocol == NET_FW_IP_PROTOCOL_TCP ? L"DocuCraft Companion TCP " : L"DocuCraft Companion UDP ";
    Bstr name((label + number).c_str());
    auto exe = executable();
    Com<INetFwRule> current;
    if (SUCCEEDED(rules->Item(name.p, &current.p)) && current.p) {
        Bstr app, ports;
        NET_FW_ACTION action;
        NET_FW_RULE_DIRECTION direction;
        VARIANT_BOOL enabled;
        long proto;
        if (SUCCEEDED(current.p->get_Enabled(&enabled)) && enabled &&
            SUCCEEDED(current.p->get_Protocol(&proto)) && proto == protocol &&
            SUCCEEDED(current.p->get_Direction(&direction)) && direction == NET_FW_RULE_DIR_IN &&
            SUCCEEDED(current.p->get_Action(&action)) && action == NET_FW_ACTION_ALLOW &&
            SUCCEEDED(current.p->get_LocalPorts(&ports.p)) && ports.p && number == ports.p &&
            SUCCEEDED(current.p->get_ApplicationName(&app.p)) && app.p && !_wcsicmp(app.p, exe.c_str()))
            return true;
        if (change && FAILED(rules->Remove(name.p))) return false;
    }
    if (!change) return false;
    Com<INetFwRule> next;
    if (FAILED(CoCreateInstance(__uuidof(NetFwRule), nullptr, CLSCTX_INPROC_SERVER,
                                IID_PPV_ARGS(&next.p)))) return false;
    Bstr app(exe.c_str()), ports(number.c_str()), local(L"LocalSubnet");
    return SUCCEEDED(next.p->put_Name(name.p)) &&
           SUCCEEDED(next.p->put_ApplicationName(app.p)) &&
           SUCCEEDED(next.p->put_Protocol(protocol)) &&
           SUCCEEDED(next.p->put_LocalPorts(ports.p)) &&
           SUCCEEDED(next.p->put_RemoteAddresses(local.p)) &&
           SUCCEEDED(next.p->put_Direction(NET_FW_RULE_DIR_IN)) &&
           SUCCEEDED(next.p->put_Action(NET_FW_ACTION_ALLOW)) &&
           SUCCEEDED(next.p->put_Enabled(VARIANT_TRUE)) &&
           SUCCEEDED(rules->Add(next.p));
}

bool firewall(int tcpPort, bool change) {
    if (tcpPort != companionPort && tcpPort != fallbackTcpPort) return false;
    Com<INetFwPolicy2> policy;
    Com<INetFwRules> rules;
    return SUCCEEDED(CoCreateInstance(__uuidof(NetFwPolicy2), nullptr, CLSCTX_INPROC_SERVER,
                                     IID_PPV_ARGS(&policy.p))) &&
           SUCCEEDED(policy.p->get_Rules(&rules.p)) && rules.p &&
           rule(rules.p, NET_FW_IP_PROTOCOL_TCP, tcpPort, change) &&
           rule(rules.p, NET_FW_IP_PROTOCOL_UDP, companionPort, change);
}
}

bool firewallReady(int tcpPort) { return firewall(tcpPort, false); }
bool installFirewall(int tcpPort) { return firewall(tcpPort, true); }

bool requestFirewall(int tcpPort) {
    auto exe = executable();
    SHELLEXECUTEINFOW launch{};
    launch.cbSize = sizeof launch;
    launch.fMask = SEE_MASK_NOCLOSEPROCESS;
    launch.lpVerb = L"runas";
    launch.lpFile = exe.c_str();
    launch.lpParameters = tcpPort == fallbackTcpPort ? L"--setup-firewall-fallback" : L"--setup-firewall";
    launch.nShow = SW_HIDE;
    if (!ShellExecuteExW(&launch) || !launch.hProcess) return false;
    WaitForSingleObject(launch.hProcess, 10000);
    CloseHandle(launch.hProcess);
    return firewallReady(tcpPort);
}
}
