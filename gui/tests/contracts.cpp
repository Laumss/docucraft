#include "app_state.h"
#include "cli_runner.h"
#include "companion_protocol.h"
#include "localsend_client.h"

#include <algorithm>
#include <cmath>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <stdexcept>

using namespace desktop;
namespace fs = std::filesystem;
static int failures;
#define CHECK(value) do { if (!(value)) { std::cerr << __LINE__ << ": " #value "\n"; ++failures; } } while (0)

static void arguments() {
    Form form;
    for (auto ext : {"mobi", "PRC", "AzW3", "kf8"}) {
        form.select(std::string("图 文.") + ext);
        CHECK(form.mode == Mode::Auto);
        form.detected = Mode::Comic;
        auto automatic = convertArgs(form);
        CHECK(!automatic.has("--comic") && !automatic.has("--text"));
        CHECK(form.outputName() == "图 文_docucraft.cbz");
        form.mode = Mode::Text;
        CHECK(convertArgs(form).has("--text") && form.outputName() == "图 文_docucraft.pdf");
        form.detected = Mode::Text;
        form.mode = Mode::Comic;
        CHECK(convertArgs(form).has("--comic"));
    }
    form.select("auto.azw3");
    form.mode = Mode::Text;
    form.output = "chosen.pdf";
    form.identified("auto.azw3", Mode::Comic);
    CHECK(form.output == "chosen.pdf" && form.effective() == Mode::Text);
    form.mode = Mode::Auto;
    CHECK(form.effective() == Mode::Comic);
    form.select("other.mobi");
    form.identified("auto.azw3", Mode::Comic);
    CHECK(form.effective() == Mode::Auto && form.output.empty());
    form.identified("other.mobi", Mode::Text);
    CHECK(form.output == "other_docucraft.pdf");
    form.select("book.DOCX");
    form.pageWidth = 1920;
    form.quality = 90;
    form.main.path = "字体 1.ttc";
    form.background = "paper.png";
    form.ruling = 2;
    auto text = convertArgs(form);
    CHECK(text.get("--job-id") == "gui" && text.get("--input") == form.input);
    CHECK(text.get("--output") == form.output && text.has("--text"));
    CHECK(text.get("--font") == form.main.path && !text.has("--font-family"));
    CHECK(text.get("--ruling-style") == "dashed" && text.get("--background") == form.background);
    CHECK(text.get("--page-width") == "1536" && text.get("--font-size") == "35.2");
    form.select("review.pdf");
    form.pdf.stroke = 4;
    form.pdf.ink = -3;
    form.pdf.picture = 18;
    form.pdf.fill = -5;
    form.pdf.ocr = true;
    auto pdf = convertArgs(form);
    CHECK(pdf.has("--pdf-raster") && pdf.has("--pdf-ocr") && !pdf.has("--background"));
    CHECK(pdf.get("--quality") == "95" && pdf.get("--page-width") == "1920");
    CHECK(pdf.get("--pdf-gamma") == "2.1" && pdf.get("--pdf-stroke") == "0.04");
    CHECK(pdf.get("--pdf-contrast") == "0.7" && pdf.get("--pdf-image-contrast") == "0.9");
    CHECK(pdf.get("--pdf-fill-tone") == "-0.5");
    form.pdf.ink = 6;
    auto preview = previewArgs(form, "sample.pgm");
    CHECK(preview.get("--preview-pdf-tone") == "sample.pgm" && !preview.has("--input"));
    CHECK(!preview.has("--pdf-ocr") && preview.get("--pdf-stroke") == "0.04");
    CHECK(preview.get("--pdf-contrast") == "1.6" && preview.get("--pdf-gamma") == "2.1");
    form.select("comic.cbz");
    form.comic.spread = 1;
    form.comic.split = 1;
    form.comic.dither = 2;
    auto comic = convertArgs(form);
    CHECK(comic.has("--comic") && comic.get("--dither") == "fs");
    CHECK(comic.get("--comic-spread") == "ltr" && !comic.has("--comic-split"));
    form.mode = Mode::Print;
    form.select("image folder");
    form.print.layout = 2;
    auto print = convertArgs(form);
    CHECK(print.has("--print") && print.get("--print-layout") == "4up");
    CHECK(print.get("--paper") == "A4" && print.get("--print-dpi") == "300");
    CHECK(!print.has("--font") && !print.has("--comic"));
    CHECK(quoteArg(L"") == L"\"\"");
    CHECK(quoteArg(L"dir with spaces\\") == L"\"dir with spaces\\\\\"");
    CHECK(quoteArg(L"a\"b") == L"\"a\\\"b\"");
}

static void progress() {
    Progress p;
    CHECK(p.parse("[cli] parse 1%") && p.percent == 1);
    CHECK(p.parse("[gui] ocr 41%") && p.stage == "ocr" && p.percent == 41);
    CHECK(p.parse("[device-A] package 90%") && p.stage == "package");
    CHECK(p.parse("PROGRESS stage=4 percent=100") && p.stage == "done");
    CHECK(!p.parse("PROGRESS stage=4 percent=100x") && !p.parse("[cli] parse 111%"));
    CHECK(!p.parse("[error] failed 23%"));
    p.finish(7);
    CHECK(p.stage == "failed" && p.code == 7);
    p.finish(8);
    CHECK(p.stage == "cancelled");
    p.finish(0);
    CHECK(p.stage == "done" && p.percent == 100);
}

static void localSend() {
    LocalPeer peer{"Screen", "127.0.0.1", "peer", 53317, true};
    std::string identity(64, 'f'), hash(64, 'a');
    auto request = prepareUpload(peer, identity, "reading.pdf", 1001, hash);
    auto file = request["files"]["file-ffffffff"];
    CHECK(file["hash"] == hash && file["sha256"] == hash && file["size"] == 1001);
    CHECK(request["info"]["alias"] == "Hardcopy GUI" && file["fileType"] == "application/pdf");
    for (auto invalid : {R"({})", R"({"sessionId":"","files":{"a":"ok"}})",
                         R"({"sessionId":"ok","files":{"a":""}})", R"({"sessionId":"ok"})",
                         R"({"sessionId":"ok","files":{"b":"wrong"}})", "bad"}) {
        CHECK(uploadPath(invalid, "a").empty());
    }
    CHECK(uploadPath(R"({"sessionId":"s","files":{"a":"t+"}})", "a") ==
          "/api/localsend/v2/upload?sessionId=s&fileId=a&token=t%2B");
}

static void remoteArgs() {
    json opts = {{"pageWidth", 1440}, {"pageHeight", 1920}, {"fontPathKai", "remote"},
                 {"fontPathMono", "remote"}, {"fontPath", "unsafe"}, {"fontSize", 32},
                 {"paragraphSpacing", 16}, {"marginLeft", 67}, {"marginTopU", 13.4},
                 {"pdfOcr", true}, {"orientation", "vertical-rtl"}};
    auto phone = phoneArgs("book.mobi", "out.pdf", opts, {{"fontKai", "local.ttf"}}, {}, {});
    CHECK(phone.has("--text") && !phone.has("--comic") && phone.has("--vertical"));
    CHECK(phone.get("--font-mono") == "local.ttf" && phone.get("--font") != "unsafe");
    CHECK(phone.get("--margin-left-px") == "67" && phone.get("--margin-top") == "13.4");
    CHECK(phone.get("--paragraph-spacing") == "0.5" && phone.has("--pdf-ocr"));
    Form pc;
    pc.mode = Mode::Print;
    pc.main.path = "pc.ttf";
    auto overrides = phoneArgs("file.azw3", "out.pdf", opts, {}, {}, pc);
    CHECK(overrides.has("--text") && !overrides.has("--print") && !overrides.has("--pdf-ocr"));
    CHECK(overrides.get("--font") == "pc.ttf" && overrides.get("--font-size") == "33");
    CHECK(overrides.get("--page-width") == "1440" && overrides.get("--page-height") == "1920");
    CHECK(phoneArgs("file.kf8", "out.cbz", opts, {}, {}, pc).has("--comic"));
    CHECK(!overrides.has("--ocr-by-content"));
    CHECK(phoneArgs("file.pdf", "out.pdf", opts, {}, {}, {}).has("--ocr-by-content"));
    CHECK(!phoneArgs("file.pdf", "out.cbz", opts, {}, {}, pc).has("--ocr-by-content"));
    opts["pdfMode"] = "raster";
    CHECK(phoneArgs("file.pdf", "out.pdf", opts, {}, {}, pc).has("--ocr-by-content"));
    CHECK(phoneArgs("paper.pdf", "out.pdf", opts, {}, {}, pc).has("--pdf-raster"));
    opts["pageWidth"] = 4294967936ull;
    bool rejected = false;
    try { phoneArgs("paper.pdf", "out.pdf", opts, {}, {}, pc); }
    catch (const std::invalid_argument&) { rejected = true; }
    CHECK(rejected);
}

static void protocol(const fs::path& root) {
    Settings settings(root);
    CompanionProtocol api(settings, "Desktop", root / "downloads", "");
    std::string auth;
    auto query = [&](std::string path, std::string data = "", std::string method = "POST",
                     std::map<std::string, std::string> headers = {}) {
        headers["authorization"] = auth;
        size_t pos = 0;
        return api.handle({method, "/api/v1/" + path, headers, data.size()},
            [&](char* dest, size_t count) {
                auto n = data.copy(dest, count, pos);
                pos += n;
                return n;
            });
    };
    auto httpGet = [&](const std::string& target) {
        Request request{};
        std::string head = "GET /api/v1/" + target + " HTTP/1.1\r\nHost: localhost";
        if (!auth.empty()) head += "\r\nAuthorization: " + auth;
        CHECK(parseHeaders(head, request));
        return api.handle(request, {});
    };
    auto info = query("info", "", "GET").body;
    auto probe = httpGet("info?probe=1");
    CHECK(probe.status == 200 && probe.body == info);
    CHECK(info["service"] == "hardcopy-companion" && info["port"] == 53421);
    CHECK(info["protocolVersion"] == 1 && info["pairingEnabled"] == true);
    CHECK(query("jobs", "{}").status == 401);
    auto pair = query("pair", "{}");
    CHECK(pair.status == 200 && pair.body.value("token", "").size() == 64);
    auth = "Bearer " + pair.body.value("token", "");
    CHECK(query("pair", "{}").status == 403);
    CHECK(query("jobs", R"({"type":"bad"})").status == 400);
    std::string item = R"({"type":"convert","fileName":"../../book.epub","options":{"batchId":"a"}})";
    auto first = query("jobs", item);
    auto second = query("jobs", item);
    CHECK(first.status == 201 && first.body.value("id", "").size() == 32);
    auto id = first.body.value("id", "");
    std::string path = "jobs/" + id;
    CHECK(query(path + "/output", "", "GET").status == 409);
    CHECK(query(path + "/assets/fontBold", "test").status == 400);
    CHECK(query(path + "/assets/font", "").status == 413);
    CHECK(query(path + "/assets/font", "replaced").status == 200);
    CHECK(query(path + "/assets/font", "sample", { "POST" },
                {{"x-asset-also", "fontKai, fontSans"}, {"x-file-name", "../a.ttf"}}).status == 200);
    auto uploaded = query(path + "/input", "abc");
    auto queued = [](const json& state) {
        return state.value("status", "") == "processing" && state.value("stage", "") == "queued" &&
               state.value("progress", -1) == 0 && state.value("receivedBytes", 0) == 3;
    };
    CHECK(uploaded.status == 202 && queued(uploaded.body));
    CHECK(queued(query(path, "", "GET").body));
    auto poll = httpGet(path + "?refresh=1");
    CHECK(poll.status == 200 && poll.body == uploaded.body);
    CHECK(query(path + "/input", "abc").status == 409);
    bool converted = false;
    api.processNext([&](const Args& args, const Cancel& cancel, const Log& log) {
        CHECK(!cancel && args.get("--font-kai") == args.get("--font"));
        CHECK(fs::file_size(fs::u8path(args.get("--font-sans"))) == 6);
        log("[gui] ocr 40%");
        CHECK(query(path, "", "GET").body["stage"] == "ocr");
        std::ofstream(fs::u8path(args.get("--output"))) << "document";
        converted = true;
        return 0;
    });
    CHECK(converted && query(path, "", "GET").body["outputReady"] == true);
    auto output = query(path + "/output", "", "GET");
    CHECK(output.status == 200 && fs::file_size(output.file) == 8);
    for (const auto& entry : fs::directory_iterator(root / "jobs" / id))
        CHECK(entry.path() == output.file);
    auto next = "jobs/" + second.body.value("id", "");
    auto cancelled = query(next + "/cancel", R"({"batch":true})").body;
    CHECK(cancelled["cancelled"] == true && cancelled["message"] == "Batch cancelled on PC");
    CHECK(query(next + "/input", "ignored").body["code"] == "cancelled");
    CHECK(query("jobs", item).body["code"] == "batch_cancelled");
    CHECK(query(path, "", "GET").body["status"] == "completed" && fs::exists(output.file));
    auto comic = query("jobs", R"({"type":"convert","fileName":"page.mobi","outputFormat":"CbZ"})");
    path = "jobs/" + comic.body.value("id", "");
    CHECK(query(path + "/input", "abc").status == 202);
    api.processNext([](const Args& args, const Cancel&, const Log&) {
        CHECK(args.has("--comic") && !args.has("--text"));
        auto target = fs::u8path(args.get("--output"));
        CHECK(target.filename() == "output.cbz");
        std::ofstream(target) << "comic";
        return 0;
    });
    auto archive = query(path + "/output", "", "GET");
    CHECK(archive.status == 200 && archive.file.extension() == ".cbz");
    auto recv = query("jobs", R"({"type":"receive","fileName":"../book.pdf"})");
    fs::create_directories(root / "downloads");
    std::ofstream(root / "downloads/book.pdf") << "first";
    path = "jobs/" + recv.body.value("id", "");
    auto collision = root / "downloads" / (recv.body.value("id", "") + ".part");
    std::ofstream(collision) << "preserved";
    CHECK(query(path + "/input", "more").status == 202);
    api.processNext({});
    CHECK(query(path, "", "GET").body["outputBytes"] == 4);
    auto delivered = query(path + "/output", "", "GET");
    CHECK(delivered.status == 200 && delivered.file.parent_path() == root / "downloads");
    CHECK(fs::file_size(delivered.file) == 4);
    CHECK(!fs::exists(root / "jobs" / recv.body.value("id", "")));
    CHECK(fs::file_size(root / "downloads/book.pdf") == 5);
    CHECK(fs::exists(collision) && fs::file_size(collision) == 9);
    auto upload = query("jobs", R"({"type":"receive","fileName":"other.pdf"})");
    std::string uploadPath = upload.body.value("uploadPath", "");
    auto uploadId = upload.body.value("id", "");
    auto stopped = api.handle({"POST", uploadPath, {{"authorization", auth}}, 90000},
        [&](char* dest, size_t count) {
            api.cancel(uploadId);
            std::fill_n(dest, count, 'x');
            return count;
        });
    CHECK(stopped.status == 409 && stopped.body["message"] == "Cancelled on PC");
    CHECK(!fs::exists(root / "jobs" / uploadId) && !fs::exists(root / "downloads/other.pdf"));
    auto start = [&] {
        auto job = query("jobs", R"({"type":"convert","fileName":"cancel.pdf"})");
        path = "jobs/" + job.body.value("id", "");
        CHECK(query(path + "/input", "document").status == 202);
    };
    start();
    fs::path partial;
    api.processNext([&](const Args& args, const Cancel& signal, const Log& log) {
        partial = fs::u8path(args.get("--output"));
        std::ofstream(partial) << "partial";
        log("[gui] done 100%");
        CHECK(query(path + "/cancel").body["message"] == "Cancelled on Supernote");
        CHECK(signal);
        return 8;
    });
    CHECK(query(path, "", "GET").body["cancelled"] == true && !fs::exists(partial));
    start();
    api.processNext([&](const Args& args, const Cancel&, const Log& log) {
        partial = fs::u8path(args.get("--output"));
        std::ofstream(partial) << "partial";
        log("[gui] done 100%");
        return 7;
    });
    CHECK(query(path, "", "GET").body["status"] == "failed");
    CHECK(!fs::exists(partial) && query(path + "/output", "", "GET").status == 409);
    start();
    api.processNext([](const Args&, const Cancel&, const Log&) { return 0; });
    CHECK(query(path, "", "GET").body["status"] == "failed");
    CHECK(api.info()["pairingEnabled"] == false);
    Form form;
    form.main.family = "汉字";
    form.pdf.fill = 7;
    settings.saveForm(form);
    settings.bind({"test","host","fp"});
    Settings restored(root);
    CHECK(restored.form().main.family == form.main.family && restored.form().pdf.fill == 7);
    CHECK(restored.peer().fingerprint == "fp" && restored.tokens().size() == 1);
    CHECK(fs::exists(root / "gui_settings.json"));
    for (int i = 0; i <= 5; ++i) {
        form.applyPreset(i);
        settings.saveForm(form);
        auto saved = Settings(root).form();
        CHECK(saved.preset == i && saved.indent == form.indent && saved.rtl == form.rtl);
        CHECK(saved.main.family == form.main.family && saved.pdf.fill == form.pdf.fill);
    }
    auto file = root / "gui_settings.json";
    std::ofstream(file) << R"({"form":{"fontSize":22,"uiScalePercent":125}})";
    Settings scaled(root);
    const auto scaledForm = scaled.form();
    scaled.saveForm(scaledForm);
    CHECK(json::parse(std::ifstream(file))["form"]["uiScalePercent"] == 125);
    auto normal = scaledForm;
    normal.uiScalePercent = 100;
    CHECK(convertArgs(scaledForm).values == convertArgs(normal).values);
    CHECK(previewArgs(scaledForm, "test.pgm", 0).values == previewArgs(normal, "test.pgm", 0).values);
    std::ofstream(file) << R"({"form":{"fontSize":22,"uiScalePercent":0}})";
    auto recovered = Settings(root).form();
    CHECK(recovered.uiScalePercent == 100 && recovered.fontSize == 22);
    std::ofstream(file) << R"({"form":{"pdf":{"watermark":-2147483648}},"localSend":{"port":-1}})";
    Settings invalid(root);
    CHECK(invalid.form().pdf.watermark == 0 && invalid.peer().port == 53317);
    std::ofstream(file) << R"({"form":{"fontSize":25,"preset":4294967297}})";
    CHECK(Settings(root).form().fontSize == 22);
    std::ofstream(file) << R"({"form":{"fontSize":25,"pdf":{"stroke":null}}})";
    CHECK(Settings(root).form().fontSize == 22);
}

int main() {
    arguments();
    progress();
    localSend();
    remoteArgs();
    auto root = fs::temp_directory_path() / ("gui-test-" + randomHex(8));
    if (!fs::create_directory(root)) return 2;
    try {
        protocol(root);
    } catch (const std::exception& e) {
        std::cerr << e.what() << '\n';
        ++failures;
    }
    fs::remove_all(root);
    if (failures) return 1;
    std::cout << "GUI contracts passed\n";
}
