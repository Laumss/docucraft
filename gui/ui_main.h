#pragma once
#include "ui_companion.h"

namespace desktop {
struct Preview {
    struct Page {
        int width = 0, height = 0, pages = 1;
        std::vector<unsigned char> pixels;
        std::string error;
    };
    Cancel stop{false};
    int index = 0;
    unsigned texture = 0;
    bool enabled = false;
    std::string path;
    Args requested, running;
    Page page;
    double due = 0;
    std::future<Page> render;
    void draw(const Form& form);
    ~Preview();
};

struct App {
    Settings& settings;
    Form form;
    CompanionPanel companion;
    Preview preview;
    explicit App(Settings&);
    ~App();
    void draw(std::string dropped);
    void select(std::string);
    void launch(bool inspect = false);
    bool busy() const { return worker.valid(); }

private:
    Cancel stop{false}, stopDetect{false};
    std::mutex mutex;
    Progress progress;
    std::deque<std::string> log;
    std::string saved, error, detecting;
    bool hasTask = false, goToConvert = false, inspectFonts = false;
    double nextSave = 0;
    std::future<int> worker;
    std::future<Mode> detection;
    void tick();
    void progressPanel();
};
}
