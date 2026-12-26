#ifndef DOCUCRAFT_PDF_ANNOTATION_EXPORTER_H_
#define DOCUCRAFT_PDF_ANNOTATION_EXPORTER_H_

#include <filesystem>

#include "../include/docucraft/api.h"

namespace docucraft {
class Logger;

// Apply Supernote handwriting stored in a HCAN packet to an existing PDF as
// standard PDF Ink annotations. HCAN v2 retains editable centerlines and uses
// the native pressure-aware contours for each annotation appearance stream.
// Existing page contents/annotations are kept.
ink_status_t exportPdfAnnotations(const std::filesystem::path& inputPdf,
                                  const std::filesystem::path& outputPdf,
                                  const std::filesystem::path& packetPath,
                                  const char* author,
                                  float markerOpacity,
                                  const int* inkColorMap,
                                  Logger* log);

}  // namespace docucraft

#endif  // DOCUCRAFT_PDF_ANNOTATION_EXPORTER_H_
