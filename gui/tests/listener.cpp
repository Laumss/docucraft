// Windows-only integration test. Never listen outside loopback or touch firewall rules.
#include <winsock2.h>
#include "companion_server.h"
#include <iostream>
#include <stdexcept>

using namespace desktop;

namespace {
struct Socket {
    SOCKET value;
    explicit Socket(int kind) : value(socket(AF_INET, kind, 0)) {
        if (value == INVALID_SOCKET) throw std::runtime_error("socket failed");
    }
    ~Socket() { closesocket(value); }
};

sockaddr_in loopback(int port) {
    sockaddr_in address{};
    address.sin_family = AF_INET;
    address.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    address.sin_port = htons(static_cast<u_short>(port));
    return address;
}

void check(bool ok, const char* what) {
    if (!ok) throw std::runtime_error(what);
}

bool occupy(Socket& socket, int port) {
    auto address = loopback(port);
    if (!bind(socket.value, reinterpret_cast<sockaddr*>(&address), sizeof address)) {
        check(!listen(socket.value, 1), "cannot hold port");
        return true;
    }
    int error = WSAGetLastError();
    check(error == WSAEADDRINUSE || error == WSAEACCES, "unexpected bind failure");
    return false;
}

void exercise(Settings& settings, int expected, bool retry = false) {
    auto blocker = retry ? std::make_unique<Socket>(SOCK_STREAM) : nullptr;
    if (blocker) check(occupy(*blocker, expected), "fallback port unavailable to test");
    CompanionProtocol api(settings, "Loopback", settings.root / "inbox", "");
    CompanionServer server(api, ListenScope::Loopback);
    std::cout << server.status << std::endl;
    if (blocker) {
        check(!server.tcpPort, "both TCP ports occupied");
        server.retry();
        check(!server.tcpPort, "must not start until a port is available");
        blocker.reset();
        server.retry();
        std::cout << "Retried: " << server.status << std::endl;
    }
    check(server.tcpPort == expected, "wrong TCP listener");
    server.retry();
    check(server.tcpPort == expected, "retry changed live listener");

    auto udp = loopback(53421);
    Socket probe(SOCK_DGRAM);
    DWORD timeout = 3000;
    check(!setsockopt(probe.value, SOL_SOCKET, SO_RCVTIMEO,
                      reinterpret_cast<const char*>(&timeout), sizeof timeout), "timeout");
    check(sendto(probe.value, discovery, sizeof(discovery)-1, 0,
                 reinterpret_cast<sockaddr*>(&udp), sizeof udp) > 0, "discovery");
    char reply[4096];
    int n = recv(probe.value, reply, sizeof reply, 0);
    check(n > 0, "missing discovery reply");
    auto found = json::parse(reply, reply + n);
    check(found == api.info() && found.at("port") == expected, "discovery port mismatch");

    auto tcp = loopback(expected);
    Socket client(SOCK_STREAM);
    check(!connect(client.value, reinterpret_cast<sockaddr*>(&tcp), sizeof tcp), "connect");
    check(!setsockopt(client.value, SOL_SOCKET, SO_RCVTIMEO,
                      reinterpret_cast<const char*>(&timeout), sizeof timeout), "timeout");
    const char request[] = "GET /api/v1/info HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n";
    check(send(client.value, request, sizeof(request)-1, 0) == int(sizeof(request)-1), "GET info");
    check(!shutdown(client.value, SD_SEND), "client request shutdown");
    std::string response;
    while ((n = recv(client.value, reply, sizeof reply, 0)) > 0) response.append(reply, n);
    auto body = response.find("\r\n\r\n");
    check(!n && response.rfind("HTTP/1.1 200 ",0) == 0 && body != response.npos, "HTTP info failed");
    check(json::parse(response.substr(body+4)) == found, "HTTP and UDP disagree");
    api.enablePairing();
    auto pair = api.handle({"POST", "/api/v1/pair", {}, 0}, {});
    check(pair.status == 200 && pair.body.at("port") == expected, "pairing port mismatch");
}


}

int main() {
    WSADATA data{};
    if (WSAStartup(MAKEWORD(2,2), &data)) return 2;
    auto root = fs::temp_directory_path() / ("dc-listener-" + randomHex(10));
    if (!fs::create_directory(root)) return 2;
    int result = 0;
    try {
        Settings settings(root);
        // The default can already fall inside a Windows exclusion range.
        bool available = false;
        {
            Socket probe(SOCK_STREAM);
            available = occupy(probe, 53421);
        }
        if (available) exercise(settings, 53421);
        Socket primary(SOCK_STREAM);
        occupy(primary, 53421);
        exercise(settings, 43421, true);
    } catch (const std::exception& e) {
        std::cerr << e.what() << std::endl;
        result = 1;
    }
    fs::remove_all(root);
    WSACleanup();
    return result;
}
