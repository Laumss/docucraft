#pragma once
#include "companion_protocol.h"

namespace desktop {
enum class ListenScope { Lan, Loopback };

class CompanionServer {
public:
    explicit CompanionServer(CompanionProtocol&, ListenScope scope = ListenScope::Lan);
    ~CompanionServer();
    void retry();
    std::string status;
    int tcpPort = 0;
private:
    const ListenScope scope_;
    struct Impl;
    std::unique_ptr<Impl> impl_;
};

bool firewallReady(int tcpPort);
bool installFirewall(int tcpPort);
bool requestFirewall(int tcpPort);
}
