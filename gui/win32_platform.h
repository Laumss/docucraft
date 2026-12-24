#pragma once
#include "app_state.h"
#include <functional>

namespace desktop {
enum class Dialog { Book, Folder, Font, Background, SavePdf, SaveComic };
std::string browse(Dialog type);
std::string computerName();
std::string windowsFont();
fs::path dataFolder();
fs::path inboxFolder();
void openDocument(const std::string&);
void trace(const std::string&);
void runWindow(const int& uiScalePercent, const std::function<void(std::string)>& draw);
}
