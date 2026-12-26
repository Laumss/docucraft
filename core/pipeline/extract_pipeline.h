#pragma once

#include "pipeline.h"

namespace docucraft {

ink_status_t extractSource(const std::filesystem::path& input,
                        const std::filesystem::path& outDir,
                        const Options& opts,
                        const char* jobId,
                        ink_progress_cb progressCb,
                        void* progressUserdata,
                        Logger* log);

}  // namespace docucraft
