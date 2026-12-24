#pragma once

#include "app_state.h"

namespace desktop {
json prepareUpload(const LocalPeer&, const std::string& identity, const std::string& filename,
                   uint64_t size, const std::string& hash);
std::string uploadPath(const std::string& response, const std::string& id);
LocalPeer probe(const std::string& ip, int port = 53317);
std::vector<LocalPeer> scan();
void sendFile(const LocalPeer&, const fs::path&);
}
