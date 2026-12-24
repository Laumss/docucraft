#include "ui_companion.h"
#include "localsend_client.h"
#include "win32_platform.h"
#include <imgui.h>
#include <imgui_stdlib.h>
#include <algorithm>

namespace desktop {
CompanionPanel::CompanionPanel(Settings& store)
    : settings(store), protocol(store, "DocuCraft PC - " + computerName(), inboxFolder(), windowsFont()),
      server(protocol), bound(store.peer()), ready(firewallReady(server.tcpPort)) {}

static void jobs(CompanionProtocol& api) {
    auto all = api.views();
    if (all.empty()) {
        ImGui::TextDisabled("No remote jobs yet.");
        return;
    }
    std::set<std::string> groups;
    for (auto& first : all) {
        auto group = first.batchId;
        if (!group.empty() && !groups.insert(group).second) continue;
        ImGui::PushID(first.id.c_str());
        if (!group.empty()) {
            int done = 0, total = first.batchCount;
            bool pending = false;
            for (auto& job : all) if (job.batchId == group) {
                if (job.status == "completed") ++done;
                if (!job.finished()) pending = true;
                total = std::max(total, job.batchCount);
            }
            ImGui::Text("Batch    %d / %d completed", done, std::max(total, done));
            if (pending || done < total) {
                ImGui::SameLine();
                if (ImGui::SmallButton("Cancel batch")) api.cancel(first.id, true);
            }
        }
        for (auto& j : all) {
            if (group.empty() ? first.id != j.id : group != j.batchId) continue;
            ImGui::PushID(j.id.c_str());
            if (!group.empty()) {
                ImGui::Text("[%lld/%d]", static_cast<long long>(j.batchIndex) + 1, j.batchCount);
                ImGui::SameLine();
            }
            ImGui::TextWrapped("%s", j.fileName.c_str());
            if (j.finished()) {
                ImGui::TextWrapped("%s  %s", j.stage.c_str(), j.message.c_str());
            } else {
                auto caption = j.stage + "  " + std::to_string(j.progress) + "%";
                ImGui::ProgressBar(j.progress * .01f, {-ImGui::GetFontSize() * 6, 0}, caption.c_str());
                ImGui::SameLine();
                if (ImGui::SmallButton("Cancel")) api.cancel(j.id);
            }
            ImGui::PopID();
        }
        ImGui::Separator();
        ImGui::PopID();
    }
}

void CompanionPanel::draw(const Form& f) {
    auto info = protocol.info();
    ImGui::SeparatorText("Supernote Companion");
    ImGui::TextWrapped("%s    %s", info.value("name", "").c_str(), server.status.c_str());
    if (!server.tcpPort) {
        if (ImGui::Button("Retry connection")) {
            server.retry();
            ready = firewallReady(server.tcpPort);
        }
        return;
    }
    if (server.tcpPort == fallbackTcpPort)
        ImGui::TextWrapped("TCP 53421 is unavailable. Using fallback TCP %d. "
                           "If a previous connection fails, rebind on Supernote.", server.tcpPort);
    ImGui::TextDisabled("Device ID  %s", settings.deviceId().c_str());
    ImGui::TextWrapped("%s", ready ? "Windows Firewall rules enabled." :
        "Windows Firewall rules for this application could not be verified.");
    if (!ready && ImGui::Button("Allow LAN access (administrator)")) ready = requestFirewall(server.tcpPort);
    if (info.at("pairingEnabled").get<bool>()) ImGui::TextColored({.04f,.41f,.27f,1}, "Pairing open");
    else if (ImGui::Button("Allow pairing for 2 minutes")) protocol.enablePairing();
    if (ImGui::Checkbox("Use PC settings for Supernote jobs", &overrideForm))
        protocol.setOverride(overrideForm ? std::optional<Form>(f) : std::nullopt);
    if (overrideForm) ImGui::TextWrapped("The device still selects the file, output mode and page size.");
    ImGui::SeparatorText("Remote jobs");
    ImGui::Text("Active jobs    %d", protocol.active());
    jobs(protocol);
    if (ImGui::CollapsingHeader("Recent activity"))
        for (auto& entry : protocol.recent()) ImGui::BulletText("%s", entry.c_str());
}

void CompanionPanel::tick(const Form& form) {
    if (overrideForm) protocol.setOverride(form);
    auto done = [](auto& task) {
        return task.valid() && task.wait_for(std::chrono::seconds(0)) == std::future_status::ready;
    };
    try {
        if (done(discoveryTask)) {
            devices = discoveryTask.get();
            notice = devices.empty() ? "No nearby devices found." : "Choose a device below.";
        }
        if (done(deliveryTask)) {
            bound = deliveryTask.get();
            notice = (notice == "Sending..." ? "Sent to " : "Bound to ") + bound.alias;
            settings.bind(bound);
        }
    } catch (const std::exception& e) { notice = e.what(); }
}

void CompanionPanel::sender(const std::string& output, bool busy) {
    ImGui::SeparatorText("LocalSend");
    if (!bound.fingerprint.empty())
        ImGui::TextWrapped("Bound to %s at %s:%d", bound.alias.c_str(), bound.ip.c_str(), bound.port);
    bool running = discoveryTask.valid() || deliveryTask.valid();
    ImGui::BeginDisabled(running);
    std::error_code ec;
    ImGui::BeginDisabled(busy || bound.fingerprint.empty() || output.empty() ||
                         !fs::is_regular_file(fs::u8path(output), ec));
    if (ImGui::Button("Send to device")) {
        notice = "Sending...";
        deliveryTask = std::async(std::launch::async, [target = bound, output] {
            auto online = probe(target.ip, target.port);
            if (online.fingerprint != target.fingerprint)
                throw std::runtime_error("Device identity changed. Scan and bind again.");
            sendFile(online, fs::u8path(output));
            return online;
        });
    }
    ImGui::EndDisabled();
    ImGui::SameLine();
    if (ImGui::Button("Scan devices")) {
        devices.clear();
        notice = "Searching...";
        discoveryTask = std::async(std::launch::async, scan);
    }
    ImGui::SetNextItemWidth(ImGui::GetFontSize() * 10);
    ImGui::InputTextWithHint("##ip", "Device IP", &manualIp);
    ImGui::SameLine();
    ImGui::SetNextItemWidth(ImGui::GetFontSize() * 4);
    ImGui::InputInt("##port", &manualPort, 0);
    ImGui::SameLine();
    ImGui::BeginDisabled(manualIp.empty() || manualPort < 1 || manualPort > 65535);
    if (ImGui::Button("Bind IP")) {
        notice = "Connecting...";
        deliveryTask = std::async(std::launch::async, [ip = manualIp, port = manualPort] {
            return probe(ip, port);
        });
    }
    ImGui::EndDisabled();
    for (auto& peer : devices) {
        ImGui::PushID(peer.ip.c_str());
        if (ImGui::SmallButton("Bind")) {
            try {
                settings.bind(peer);
                bound = peer;
                notice = "Bound to " + peer.alias;
            } catch (const std::exception& e) { notice = e.what(); }
        }
        ImGui::SameLine();
        ImGui::TextWrapped("%s  %s:%d", peer.alias.c_str(), peer.ip.c_str(), peer.port);
        ImGui::PopID();
    }
    ImGui::EndDisabled();
    if (!notice.empty()) ImGui::TextWrapped("%s", notice.c_str());
}
}
