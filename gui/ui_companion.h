#pragma once
#include "companion_server.h"
#include <future>

namespace desktop {
struct CompanionPanel {
    explicit CompanionPanel(Settings& settings);
    void draw(const Form&);
    void sender(const std::string& output, bool busy);
    void tick(const Form&);

    Settings& settings;
    CompanionProtocol protocol;
    CompanionServer server;
    LocalPeer bound;
    bool ready, overrideForm = false;
    std::string manualIp, notice;
    int manualPort = 53317;
    std::vector<LocalPeer> devices;
    std::future<std::vector<LocalPeer>> discoveryTask;
    std::future<LocalPeer> deliveryTask;
};
}
