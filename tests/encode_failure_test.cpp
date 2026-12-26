#include "docucraft/api.h"
#include "encode/jpeg.h"
#include <cstdio>

// This executable supplies the failing encoder instead of extracting jpeg.o
// from the static core. The normal converter, workers and file staging run.
namespace docucraft {
bool encodeJpegGray(const Bitmap8&, int, std::vector<uint8_t>*) { return false; }
}

int main(int argc, char** argv) {
    if (argc != 4) return 2;
    bool done = false;
    auto progress = [](const char*, int stage, int, void* data) {
        if (stage == INK_STAGE_DONE) *static_cast<bool*>(data) = true;
    };
    const auto status = ink_convert(argv[1], argv[2], argv[3], "encode-failure",
                                    progress, &done, nullptr, nullptr);
    if (status == INK_ERR_ENCODE && !done) return 0;
    std::fprintf(stderr, "expected encode error 5, got %d, done=%d\n", status, done);
    return 1;
}
