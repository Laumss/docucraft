#ifndef DOCUCRAFT_PIPELINE_H_
#define DOCUCRAFT_PIPELINE_H_

#include <filesystem>

#include "include/docucraft/api.h"
#include "logger.h"
#include "options.h"

namespace docucraft {

// Run the full convert pipeline. Stages emitted via `progressCb` if non-null.
ink_status_t runPipeline(const std::filesystem::path& input,
                         const std::filesystem::path& output,
                         const Options& opts,
                         const char* jobId,
                         ink_progress_cb progressCb,
                         void* progressUserdata,
                         Logger* log);

// Parse `input` (TXT, MD, EPUB, PDF text reflow) and write source.json plus
// the pictures it uses into outDir (source_export.h). EPUB goes through the
// MuPDF reflow parser. Does not touch the convert session cache.
ink_status_t runExtract(const std::filesystem::path& input,
                        const std::filesystem::path& outDir,
                        const Options& opts,
                        const char* jobId,
                        ink_progress_cb progressCb,
                        void* progressUserdata,
                        Logger* log);

}  // namespace docucraft

#endif
