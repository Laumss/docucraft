#include "companion_protocol.h"
#include <algorithm>
#include <charconv>
#include <fstream>
#include <sstream>
#ifdef _WIN32
#include <windows.h>
#endif

namespace desktop {
namespace {
using Clock = std::chrono::steady_clock;
constexpr char batchCancelled[] = "Batch cancelled on PC";
constexpr char base[] = "/api/v1/jobs/";
const std::set<std::string> slots{"font", "fontSans", "fontKai", "fontFallback", "background"};

Reply error(int code, const std::string& reason) {
    return {code, {{"message", reason}}};
}

std::string asciiLower(std::string text) {
    for (auto& c : text) if (c >= 'A' && c <= 'Z') c += 'a' - 'A';
    return text;
}

std::string filename(std::string name) {
    name.erase(0, name.find_last_of("/\\") + 1);
    for (auto& c : name)
        if (static_cast<unsigned char>(c) < 32 || std::strchr("<>:\"|?*", c)) c = '_';
    while (!name.empty() && (name.back() == ' ' || name.back() == '.')) name.pop_back();
    if (name.empty()) return "input.bin";
    auto stem = name.substr(0, name.find('.'));
    for (auto& c : stem) if (c >= 'a' && c <= 'z') c -= 'a' - 'A';
    if (stem == "CON" || stem == "AUX" || stem == "PRN" || stem == "NUL" ||
        stem.rfind("COM", 0) == 0 || stem.rfind("LPT", 0) == 0) {
        if (stem.size() <= 4) name.insert(0, "_");
    }
    return name;
}

json readJson(const Request& request, const Reader& read) {
    if (request.length > 8u * 1024 * 1024) throw std::invalid_argument("Request too large");
    if (!request.length) return json::object();
    std::string bytes(size_t(request.length), 0);
    for (size_t offset = 0; offset < bytes.size();) {
        size_t n = read(bytes.data() + offset, bytes.size() - offset);
        if (!n) throw std::invalid_argument("Incomplete request");
        offset += n;
    }
    auto value = json::parse(bytes);
    if (!value.is_object()) throw std::invalid_argument("Expected JSON object");
    return value;
}

void writeStream(const fs::path& dest, uint64_t size, const Reader& read, const Cancel& stop,
                 const std::function<void(uint64_t)>& progress) {
    std::ofstream out;
    out.exceptions(std::ios::failbit | std::ios::badbit);
    out.open(dest, std::ios::binary);
    char buf[65536];
    for (uint64_t pos = 0; pos < size;) {
        if (stop) return;
        auto count = read(buf, std::min<uint64_t>(sizeof buf, size - pos));
        if (!count) throw std::runtime_error("Incomplete stream");
        out.write(buf, count);
        pos += count;
        if (progress) progress(pos);
    }
    out.close();
}
}

bool parseHeaders(const std::string& head, Request& req) {
    std::istringstream lines(head);
    std::string s, version;
    if (!std::getline(lines, s) || !(std::istringstream(s) >> req.method >> req.path >> version) ||
        version != "HTTP/1.1") return false;
    auto query = req.path.find('?');
    if (query != std::string::npos) req.path.erase(query);
    while (std::getline(lines, s)) {
        auto split = s.find(':');
        if (split == s.npos) return false;
        auto key = asciiLower(s.substr(0, split));
        auto value = s.substr(split + 1);
        value.erase(0, value.find_first_not_of(" \t"));
        value.erase(value.find_last_not_of(" \r\t") + 1);
        if (key == "transfer-encoding" || !req.headers.emplace(key, value).second) return false;
    }
    auto length = req.header("content-length");
    if (!length.empty()) {
        auto end = length.data() + length.size();
        auto result = std::from_chars(length.data(), end, req.length);
        if (result.ec != std::errc{} || result.ptr != end) return false;
    }
    return true;
}

std::string Request::header(const std::string& key) const {
    auto it = headers.find(key);
    return it == headers.end() ? "" : it->second;
}

json JobView::details() const {
    return {{"id", id}, {"type", type}, {"status", status}, {"stage", stage},
            {"message", message}, {"progress", progress}, {"receivedBytes", received},
            {"outputBytes", bytes}, {"cancelled", cancelled}, {"outputReady", status == "completed"}};
}

CompanionProtocol::CompanionProtocol(Settings& settings, std::string name, fs::path inbox,
                                     std::string fallback)
    : settings_(settings), name_(std::move(name)), inbox_(std::move(inbox)),
      fallback_(std::move(fallback)) {
    if (settings.tokens().empty()) enablePairing();
}

json CompanionProtocol::info() const {
    std::lock_guard lock(mutex_);
    return {{"service", "hardcopy-companion"}, {"version", "1.0"}, {"name", name_},
            {"port", tcpPort_}, {"protocolVersion", 1}, {"deviceId", settings_.deviceId()},
            {"pairingEnabled", Clock::now() < pairing_},
            {"capabilities", {"file-receive", "pdf-reflow", "pdf-raster", "epub-convert",
                              "mobi-convert", "cbz-convert", "job-assets"}}};
}

void CompanionProtocol::setTcpPort(int port) {
    std::lock_guard lock(mutex_);
    tcpPort_ = port;
}

void CompanionProtocol::enablePairing() {
    std::lock_guard lock(mutex_);
    pairing_ = Clock::now() + std::chrono::seconds(120);
}

void CompanionProtocol::setOverride(std::optional<Form> form) {
    std::lock_guard lock(mutex_);
    pc_ = std::move(form);
}

Reply CompanionProtocol::handle(const Request& r, const Reader& read) try {
    bool post = r.method == "POST", get = r.method == "GET";
    if (get && r.path == "/api/v1/info") return {200, info()};
    if (post && r.path == "/api/v1/pair") {
        auto client = readJson(r, read).value("name", "Supernote Hardcopy");
        auto token = randomHex(32);
        {
            std::lock_guard lock(mutex_);
            if (Clock::now() >= pairing_) return error(403, "Pairing disabled");
            settings_.remember(token);
            pairing_ = {};
            note("Paired with " + client);
        }
        auto paired = info();
        paired["token"] = token;
        return {200, std::move(paired)};
    }
    auto auth = r.header("authorization");
    auto tokens = settings_.tokens();
    if (std::none_of(tokens.begin(), tokens.end(), [&](const auto& t) {
            return !t.empty() && auth == "Bearer " + t;
        })) return error(401, "Please pair again");

    if (post && r.path == "/api/v1/jobs") return create(readJson(r, read));
    if (r.path.rfind(base, 0) != 0) return error(404, "Unknown path");
    auto path = r.path.substr(sizeof(base) - 1);
    auto sep = path.find('/');
    auto id = path.substr(0, sep);
    std::unique_lock lock(mutex_);
    auto it = jobs_.find(id);
    if (it == jobs_.end()) return error(404, "Unknown job");
    Job& j = *it->second;
    if (get && sep == path.npos) return {200, j.details()};
    if (sep == path.npos) return error(404, "Unknown path");
    auto tail = path.substr(sep + 1);
    if (get && tail == "output") {
        if (j.status != "completed") return error(409, "Output unavailable");
        return {200, {}, j.output};
    }
    lock.unlock();
    if (post && tail == "input") return upload(j, {}, r, read);
    if (post && tail.rfind("assets/", 0) == 0 && tail.size() > 7)
        return upload(j, tail.substr(7), r, read);
    if (post && tail == "cancel") {
        cancel(id, readJson(r, read).value("batch", false), true);
        lock.lock();
        return {200, j.details()};
    }
    return error(404, "Unknown path");
} catch (const json::exception&) {
    return error(400, "Invalid JSON");
} catch (const std::invalid_argument& e) {
    return error(400, e.what());
} catch (const std::exception&) {
    return error(500, "Cannot process request");
}

Reply CompanionProtocol::create(const json& spec) {
    auto j = std::make_shared<Job>();
    j->type = spec.value("type", "");
    if (j->type != "receive" && j->type != "convert") return error(400, "Unknown job type");
    j->fileName = filename(spec.value("fileName", "input.bin"));
    j->id = randomHex(16);
    j->directory = settings_.root / "jobs" / j->id;
    auto ext = extension(j->fileName);
    j->input = j->directory / "uploads" / fs::u8path("input" + (ext.empty() ? ".bin" : ext));
    if (j->type == "convert") {
        auto format = asciiLower(spec.value("outputFormat", ""));
        j->output = j->directory / (format == "cbz" ? "output.cbz" : "output.pdf");
    }
    j->options = spec.value("options", json::object());
    if (!j->options.is_object() || !validNumbers(j->options)) return error(400, "Invalid options");
    j->batchId = j->options.value("batchId", "");
    j->batchIndex = j->options.value("batchIndex", 0);
    j->batchCount = j->options.value("batchCount", 0);
    std::lock_guard lock(mutex_);
    if (stopping_) return error(503, "Service stopping");
    if (blocked_.count(j->batchId))
        return {409, {{"code", "batch_cancelled"}, {"message", batchCancelled}}};
    fs::create_directories(j->directory.parent_path());
    if (!fs::create_directory(j->directory)) return error(500, "Cannot allocate job");
    if (!fs::create_directory(j->input.parent_path())) return error(500, "Cannot stage job");
    jobs_.emplace(j->id, j);
    order_.push_back(j->id);
    return {201, {{"id", j->id}, {"status", j->status}, {"uploadPath", base + j->id + "/input"}}};
}

Reply CompanionProtocol::upload(Job& j, const std::string& slot, const Request& r, const Reader& read) {
    std::unique_lock lock(mutex_);
    bool input = slot.empty();
    if (j.cancelled) return {409, {{"code", "cancelled"}, {"message", j.message}}};
    if (j.status != "queued" || j.busy) return error(409, "Job already in progress");
    auto dest = j.input;
    if (!input) {
        if (!slots.count(slot)) return error(400, "Unknown asset slot");
        if (r.length == 0 || r.length > (1ull << 30)) return error(413, "Invalid asset size");
        auto ext = extension(filename(r.header("x-file-name")));
        dest = j.input.parent_path() / fs::u8path(slot + "-" + randomHex(8) + ext);
    } else {
        j.status = "receiving";
        j.stage = "upload";
    }
    j.busy = true;
    lock.unlock();
    bool stored = false;
    try {
        if (r.length) {
            writeStream(dest, r.length, read, j.stop, [&](uint64_t pos) {
                if (!input) return;
                std::lock_guard guard(mutex_);
                if (j.cancelled) return;
                j.received = pos;
                j.progress = int(100.0 * pos / r.length);
            });
            stored = true;
        }
    } catch (const std::exception&) { stored = false; }
    lock.lock();
    j.busy = false;
    if (j.cancelled) {
        cleanup(j);
        return {409, {{"code", "cancelled"}, {"message", j.message}}};
    }
    if (!stored) {
        if (!input) {
            std::error_code ec;
            fs::remove(dest, ec);
            return error(400, "Asset upload interrupted");
        }
        j.status = "failed";
        j.message = "Upload interrupted";
        cleanup(j);
        return {400, j.details()};
    }
    if (!input) {
        std::istringstream extra(r.header("x-asset-also"));
        std::string name;
        j.assets[slot] = dest.u8string();
        while (std::getline(extra, name, ',')) {
            name.erase(0, name.find_first_not_of(" \t"));
            name.erase(name.find_last_not_of(" \t") + 1);
            if (slots.count(name)) j.assets[name] = dest.u8string();
        }
        return {200, {{"slot", slot}, {"ok", true}, {"bytes", r.length}}};
    }
    j.status = "processing";
    j.stage = "queued";
    j.progress = 0;
    queue_.push_back(jobs_.at(j.id));
    ready_.notify_one();
    return {202, j.details()};
}

void CompanionProtocol::cleanup(Job& j) {
    if (j.busy) return;
    // Only converted downloads live in the job directory. Received files live in the inbox.
    const bool keepOutput = j.status == "completed" && j.type == "convert";
    std::error_code ec;
    fs::remove_all(keepOutput ? j.input.parent_path() : j.directory, ec);
    if (ec) note("Could not remove temporary files for " + j.id);
}

void CompanionProtocol::cancel(const std::string& id, bool batch, bool remote) {
    std::lock_guard lock(mutex_);
    if (!jobs_.count(id)) return;
    auto group = jobs_.at(id)->batchId;
    bool all = batch && !group.empty();
    if (all) blocked_.insert(group);
    for (auto& [key, j] : jobs_) {
        if (j->finished() || (all ? j->batchId != group : key != id)) continue;
        j->stop = true;
        j->cancelled = true;
        j->stage = "cancelled";
        j->status = "failed";
        j->message = all ? batchCancelled : remote ? "Cancelled on Supernote" : "Cancelled on PC";
        note(j->message + " - " + j->fileName);
        cleanup(*j);
    }
    ready_.notify_all();
}

void CompanionProtocol::receive(Job& j) {
    fs::create_directories(inbox_);
    // Allocate a private staging directory on the destination volume. The
    // public job id cannot be used to predict or clobber another inbox file.
    struct Staging {
        fs::path directory;
        explicit Staging(const fs::path& inbox) : directory(inbox / randomHex(16)) {
            if (!fs::create_directory(directory)) throw std::runtime_error("Cannot stage file");
        }
        ~Staging() { std::error_code ec; fs::remove_all(directory, ec); }
    } staging(inbox_);
    auto temp = staging.directory / "upload.part";
    {
        std::ifstream source(j.input, std::ios::binary);
        writeStream(temp, j.received, [&](char* p, size_t n) {
            source.read(p, n);
            return size_t(source.gcount());
        }, j.stop, {});
        // Publication and cancellation share a lock. No later cancel can undo delivery.
        std::lock_guard lock(mutex_);
        if (!j.cancelled) {
            auto dest = inbox_ / fs::u8path(j.fileName);
            if (fs::exists(dest)) dest = inbox_ / fs::u8path(dest.stem().u8string() +
                "_" + j.id.substr(0, 8) + dest.extension().u8string());
#ifdef _WIN32
            if (!MoveFileW(temp.c_str(), dest.c_str())) throw std::runtime_error("Cannot save file");
#else
            fs::create_hard_link(temp, dest);
#endif
            j.output = dest;
            j.message = dest.u8string();
            j.bytes = j.received;
            j.status = "completed";
            j.stage = "done";
            j.progress = 100;
        }
    }
}

void CompanionProtocol::convert(Job& j, const Runner& run, const Args& args) {
    int code = run(args, j.stop, [&](const std::string& line) {
        Progress p;
        if (!p.parse(line)) return;
        std::lock_guard lock(mutex_);
        if (j.cancelled) return;
        j.stage = p.stage;
        j.progress = p.percent;
    });
    std::lock_guard lock(mutex_);
    if (j.cancelled) return;
    if (code != 0) throw std::runtime_error("Converter exit " + std::to_string(code));
    if (!fs::is_regular_file(j.output) || !(j.bytes = fs::file_size(j.output)))
        throw std::runtime_error("Converter produced no output");
    j.status = "completed";
    j.stage = "done";
    j.progress = 100;
}

bool CompanionProtocol::processNext(const Runner& run) {
    std::unique_lock lock(mutex_);
    ready_.wait(lock, [&] { return stopping_ || !queue_.empty(); });
    if (stopping_) return false;
    auto current = queue_.front();
    queue_.pop_front();
    auto& j = *current;
    if (j.cancelled) return true;
    bool save = j.type == "receive";
    int taken = 0;
    ++active_;
    j.busy = true;
    try {
        Args args;
        if (!save) {
            args = phoneArgs(j.input.u8string(), j.output.u8string(), j.options, j.assets, fallback_, pc_);
            int need = args.has("--pdf-ocr") ? 2 : 1;
            ready_.wait(lock, [&] { return j.cancelled || slots_ + need <= 2; });
            if (!j.cancelled) {
                taken = need;
                slots_ += need;
            }
        }
        if (!j.cancelled) {
            j.status = "processing";
            j.stage = save ? "saving" : "parse";
            j.progress = save ? 50 : 0;
            lock.unlock();
            if (save) receive(j);
            else convert(j, run, args);
            lock.lock();
        }
    } catch (const std::exception& e) {
        if (!lock.owns_lock()) lock.lock();
        if (!j.finished()) {
            j.status = "failed";
            j.stage = save ? "saving" : "convert";
            j.message = e.what();
        }
    }
    j.busy = false;
    --active_;
    slots_ -= taken;
    if (!j.cancelled) note(j.fileName + " - " + j.status);
    cleanup(j);
    ready_.notify_all();
    return true;
}

void CompanionProtocol::stop() {
    std::lock_guard lock(mutex_);
    stopping_ = true;
    for (auto& [id, j] : jobs_) {
        if (j->finished()) continue;
        j->stop = true;
        j->cancelled = true;
        j->stage = "cancelled";
        j->status = "failed";
        j->message = "Cancelled on PC";
        cleanup(*j);
    }
    ready_.notify_all();
}

std::vector<JobView> CompanionProtocol::views() const {
    std::lock_guard lock(mutex_);
    std::vector<JobView> list;
    for (auto& id : order_) list.push_back(*jobs_.at(id));
    return list;
}

void CompanionProtocol::note(std::string item) {
    recent_.push_front(std::move(item));
    if (recent_.size() > 20) recent_.pop_back();
}

std::deque<std::string> CompanionProtocol::recent() const {
    std::lock_guard lock(mutex_);
    return recent_;
}

int CompanionProtocol::active() const {
    std::lock_guard lock(mutex_);
    return active_;
}
}
