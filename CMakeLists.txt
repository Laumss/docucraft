cmake_minimum_required(VERSION 3.22)
project(DocuCraft LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
option(DOCUCRAFT_OPTIMIZE_ALL_CONFIGS "Optimize even in Debug on device" ON)
option(DOCUCRAFT_BUILD_TESTS "Build the CTest suite" OFF)
option(DOCUCRAFT_REQUIRE_OCR "Reject a build without ncnn and PP-OCRv5" OFF)
option(DOCUCRAFT_MOBI "Enable MOBI text extraction" ON)
option(DOCUCRAFT_TEXT_MODE        "Enable text conversion pipeline"        ON)
option(DOCUCRAFT_VERTICAL_LAYOUT "Enable vertical (CJK) layout"           ON)
option(DOCUCRAFT_EPUB            "Enable EPUB input parser"               ON)
option(DOCUCRAFT_DOCX            "Enable DOCX input parser"               ON)
option(DOCUCRAFT_PARALLEL        "Enable parallel page rendering"         ON)
option(DOCUCRAFT_COMIC           "Enable comic/manga input (CBZ/MOBI)"   ON)
option(DOCUCRAFT_DITHER          "Enable e-ink dithering (Bayer/FS)"      ON)
option(DOCUCRAFT_PRINT           "Enable note print layout (N-up PDF)"    ON)
option(DOCUCRAFT_BUILD_CLI       "Build the desktop CLI (cli/main.cpp)"   OFF)
option(DOCUCRAFT_BUILD_GUI       "Build the desktop GUI (gui/main.cpp)"   OFF)

set(MUPDF_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/third_party/mupdf-prebuilt" CACHE PATH "Patched MuPDF SDK")
if(ANDROID)
    set(mupdf_abi "${CMAKE_ANDROID_ARCH_ABI}")
elseif(MINGW)
    set(mupdf_abi x86_64)
elseif(CMAKE_SYSTEM_NAME STREQUAL "Linux")
    set(mupdf_abi linux-x86_64)
else()
    message(FATAL_ERROR "Use Linux x86_64, MinGW-w64 or Android arm64-v8a")
endif()
set(MUPDF_INCLUDE "${MUPDF_ROOT}/include")
set(MUPDF_LIB "${MUPDF_ROOT}/lib/${mupdf_abi}/libmupdf.a")
set(MUPDF_THIRD_LIB "${MUPDF_ROOT}/lib/${mupdf_abi}/libmupdf-third.a")
set(harfbuzz_SOURCE_DIR "${MUPDF_ROOT}/harfbuzz")
foreach(required "${MUPDF_INCLUDE}/mupdf/fitz.h" "${MUPDF_LIB}" "${MUPDF_THIRD_LIB}" "${harfbuzz_SOURCE_DIR}/src/hb.h")
    if(NOT EXISTS "${required}")
        message(FATAL_ERROR "Missing ${required}. Run scripts/setup_deps.py and scripts/build_mupdf for this target.")
    endif()
endforeach()

include(FetchContent)
set(JSON_BuildTests OFF CACHE BOOL "" FORCE)
FetchContent_Declare(nlohmann_json SOURCE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/nlohmann-json")
FetchContent_MakeAvailable(nlohmann_json)
set(stb_SOURCE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/stb")
# ── FreeType + HarfBuzz (text mode only) ─────────────────────────────────
if(DOCUCRAFT_TEXT_MODE)
    set(FT_DISABLE_BZIP2 ON CACHE BOOL "" FORCE)
    set(FT_DISABLE_BROTLI ON CACHE BOOL "" FORCE)
    set(FT_DISABLE_PNG ON CACHE BOOL "" FORCE)
    set(FT_DISABLE_HARFBUZZ ON CACHE BOOL "" FORCE)
    FetchContent_Declare(
        freetype
        SOURCE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/freetype"
    )
    FetchContent_MakeAvailable(freetype)

endif()
set(DOCUCRAFT_NEEDS_JPEG_ENCODER OFF)
if(DOCUCRAFT_TEXT_MODE
   OR (DOCUCRAFT_COMIC AND DOCUCRAFT_DITHER)
   OR (DOCUCRAFT_PRINT AND DOCUCRAFT_DITHER))
    set(DOCUCRAFT_NEEDS_JPEG_ENCODER ON)
endif()
# ── pugixml (M5/M6: lightweight XML) ──────────────────────────────────────
if((DOCUCRAFT_EPUB OR DOCUCRAFT_DOCX OR DOCUCRAFT_MOBI) AND NOT pugixml_POPULATED)
    FetchContent_Declare(
        pugixml
        SOURCE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/pugixml"
    )
    FetchContent_MakeAvailable(pugixml)
endif()

# ── docucraft_core sources ──────────────────────────────────────────────────
set(DOCUCRAFT_SOURCES
    core/api.cpp
    core/print/pwg.cpp
    core/options.cpp
    core/preset_resolve.cpp
    core/util/cancel.cpp
    core/render/sample_preview.cpp
    core/render/document_preview.cpp
    core/pipeline/session_cache.cpp
    core/pipeline/pipeline_utils.cpp
    core/pipeline/extract_pipeline.cpp
    core/pipeline/dispatch.cpp
)

if(DOCUCRAFT_TEXT_MODE)
    list(APPEND DOCUCRAFT_SOURCES
        core/pipeline/text_pipeline.cpp
        core/pipeline/epub_mupdf_pipeline.cpp
        core/parser/txt_parser.cpp
        core/parser/md_parser.cpp
        core/parser/bilingual_parser.cpp
        core/parser/bilingual_inline.cpp
        core/source_export.cpp
        core/parser/text_normalizer.cpp
        core/parser/text_encoding.cpp
        core/parser/zh_convert.cpp
        core/layout/horizontal_layout.cpp
        core/layout/display_math.cpp
        core/render/font_face.cpp
        core/render/page_raster.cpp
        core/render/pdf_bitmap_processor.cpp
        core/render/pdf_columns.cpp
        core/render/pdf_line_spacing.cpp
        core/pdf/streaming_pdf_writer.cpp
    )
endif()

if(DOCUCRAFT_NEEDS_JPEG_ENCODER)
    list(APPEND DOCUCRAFT_SOURCES core/encode/jpeg.cpp core/encode/flate.cpp
        core/pdf/page_image_dump.cpp)
    # PDFIN: encode baseline JPEG through MuPDF's bundled libjpeg directly.
    # Its headers come from the patched mupdf-src tree that ships with this
    # repository; only jpeg_libjpeg.cpp sees them. Without the tree, jpeg.cpp
    # falls back to MuPDF's progressive writer.
    set(_hc_libjpeg_src "${CMAKE_CURRENT_SOURCE_DIR}/third_party/mupdf-src/thirdparty/libjpeg")
    set(_hc_libjpeg_cfg "${CMAKE_CURRENT_SOURCE_DIR}/third_party/mupdf-src/scripts/libjpeg")
    if(EXISTS "${_hc_libjpeg_src}/jpeglib.h" AND EXISTS "${_hc_libjpeg_cfg}/jconfig.h")
        list(APPEND DOCUCRAFT_SOURCES core/encode/jpeg_libjpeg.cpp)
        set_source_files_properties(core/encode/jpeg_libjpeg.cpp PROPERTIES
            INCLUDE_DIRECTORIES "${_hc_libjpeg_cfg};${_hc_libjpeg_src}")
        set_source_files_properties(core/encode/jpeg.cpp PROPERTIES
            COMPILE_DEFINITIONS DOCUCRAFT_JPEG_DIRECT=1)
        message(STATUS "JPEG: baseline encoder via MuPDF libjpeg (${_hc_libjpeg_src})")
    else()
        message(STATUS "JPEG: mupdf-src libjpeg headers missing; using MuPDF progressive writer")
    endif()
endif()

if(DOCUCRAFT_TEXT_MODE AND DOCUCRAFT_VERTICAL_LAYOUT)
    list(APPEND DOCUCRAFT_SOURCES core/layout/vertical_layout.cpp)
endif()
if(DOCUCRAFT_TEXT_MODE OR DOCUCRAFT_DOCX OR DOCUCRAFT_EPUB OR DOCUCRAFT_MOBI)
    list(APPEND DOCUCRAFT_SOURCES core/parser/flow_math.cpp)
endif()
if(DOCUCRAFT_DOCX OR DOCUCRAFT_EPUB OR DOCUCRAFT_MOBI)
    list(APPEND DOCUCRAFT_SOURCES core/parser/structured_math.cpp)
endif()
if(DOCUCRAFT_MOBI OR DOCUCRAFT_COMIC)
    list(APPEND DOCUCRAFT_SOURCES core/parser/palmdb.cpp)
endif()
if(DOCUCRAFT_EPUB OR DOCUCRAFT_MOBI)
    list(APPEND DOCUCRAFT_SOURCES
        core/parser/html_normalizer.cpp
        core/parser/html_to_doc.cpp
        core/parser/epub_footnotes.cpp
        core/parser/css_subset.cpp
        core/parser/css_font_face.cpp
        core/parser/font_alias.cpp)
endif()
if(DOCUCRAFT_MOBI)
    list(APPEND DOCUCRAFT_SOURCES core/parser/ebook_mobi_parser.cpp)
endif()
if(DOCUCRAFT_EPUB)
    list(APPEND DOCUCRAFT_SOURCES core/parser/epub_parser.cpp)
endif()
if(DOCUCRAFT_DOCX)
    list(APPEND DOCUCRAFT_SOURCES core/parser/docx_parser.cpp)
endif()
list(APPEND DOCUCRAFT_SOURCES core/parser/pdf_parser.cpp
    core/parser/pdf_tables.cpp
    core/parser/pdf_reading_order.cpp
    core/pdf/annotation_exporter.cpp
    core/pdf/text_boxes.cpp)
# MuPDF EPUB layout engine (horizontal EPUB path).
if(DOCUCRAFT_TEXT_MODE)
    list(APPEND DOCUCRAFT_SOURCES core/layout/epub_mupdf.cpp
        core/pdf/raster_reflow.cpp)
endif()
# Comic-PDF image extraction reuses MuPDF; only meaningful with comic input.
if(DOCUCRAFT_COMIC)
    list(APPEND DOCUCRAFT_SOURCES core/parser/pdf_comic_parser.cpp)
endif()
if(DOCUCRAFT_DITHER)
    list(APPEND DOCUCRAFT_SOURCES
        core/image/dither.cpp
        core/image/image_decoder.cpp
        core/image/stb_impl.cpp
    )
endif()
if(DOCUCRAFT_COMIC)
    list(APPEND DOCUCRAFT_SOURCES
        core/pipeline/comic_pipeline.cpp
        core/parser/cbz_parser.cpp
        core/parser/mobi_parser.cpp
        core/util/zip_writer.cpp
    )
endif()
# Note print layout needs the stb decoder (DITHER block) and shared JPEG encoder.
if(DOCUCRAFT_PRINT AND DOCUCRAFT_DITHER)
    list(APPEND DOCUCRAFT_SOURCES core/print/print_layout.cpp)
endif()
# libwebp decoder: see the hc_webpdecoder block below. EPUBs opened through
# MuPDF (which has no WebP support) get their WebP entries re-encoded first.
set(_hc_libwebp_dir "${CMAKE_CURRENT_SOURCE_DIR}/third_party/libwebp")
set(DOCUCRAFT_WEBP OFF)
if(EXISTS "${_hc_libwebp_dir}/src/webp/decode.h")
    set(DOCUCRAFT_WEBP ON)
    if(DOCUCRAFT_NEEDS_JPEG_ENCODER)
        list(APPEND DOCUCRAFT_SOURCES core/layout/epub_webp.cpp)
    endif()
endif()
list(REMOVE_DUPLICATES DOCUCRAFT_SOURCES)

add_library(docucraft_core STATIC ${DOCUCRAFT_SOURCES})

target_include_directories(docucraft_core
    PUBLIC  ${CMAKE_CURRENT_SOURCE_DIR}/core/include
    PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/core
)

target_link_libraries(docucraft_core
    PRIVATE nlohmann_json::nlohmann_json
)

if(DOCUCRAFT_TEXT_MODE)
    target_compile_definitions(docucraft_core PRIVATE DOCUCRAFT_HAS_TEXT_MODE=1)
    target_link_libraries(docucraft_core PRIVATE freetype)
    # Reuse MuPDF's bundled HarfBuzz (fzhb_*): headers only + symbol remap.
    target_compile_definitions(docucraft_core PRIVATE DOCUCRAFT_HB_MUPDF=1)
    target_include_directories(docucraft_core PRIVATE ${harfbuzz_SOURCE_DIR}/src)
    target_compile_options(docucraft_core PRIVATE
        "-include" "${CMAKE_CURRENT_SOURCE_DIR}/core/hb_mupdf_prefix.h")
endif()

if(DOCUCRAFT_NEEDS_JPEG_ENCODER)
    target_compile_definitions(docucraft_core PRIVATE DOCUCRAFT_HAS_JPEG=1)
endif()

# ── libdeflate (text-page Flate encoder, encode/flate.cpp) ──────────────
# Writes the same zlib/deflate stream MuPDF's zlib would, 2-3x faster at
# level 1. All symbols are libdeflate_*, so it coexists with the zlib inside
# libmupdf-third. Optional: without the directory flate.cpp falls back to
# fz_deflate (PDFIN builds) and otherwise to JPEG. No feature flag — the three
# targets pick it up from the shared tree automatically.
set(_hc_libdeflate_dir "${CMAKE_CURRENT_SOURCE_DIR}/third_party/libdeflate")
if(DOCUCRAFT_NEEDS_JPEG_ENCODER AND EXISTS "${_hc_libdeflate_dir}/CMakeLists.txt")
    set(LIBDEFLATE_BUILD_SHARED_LIB OFF CACHE BOOL "" FORCE)
    set(LIBDEFLATE_BUILD_STATIC_LIB ON CACHE BOOL "" FORCE)
    set(LIBDEFLATE_DECOMPRESSION_SUPPORT "${DOCUCRAFT_MOBI}" CACHE BOOL "" FORCE)
    set(LIBDEFLATE_GZIP_SUPPORT OFF CACHE BOOL "" FORCE)
    set(LIBDEFLATE_BUILD_GZIP OFF CACHE BOOL "" FORCE)
    set(LIBDEFLATE_BUILD_TESTS OFF CACHE BOOL "" FORCE)
    set(LIBDEFLATE_INSTALL OFF CACHE BOOL "" FORCE)
    # Its CMakeLists otherwise FORCEs CMAKE_C_FLAGS_RELEASE to -O2 for the
    # whole tree (freetype/minizip are C too).
    set(LIBDEFLATE_USER_SET_RELEASE_FLAGS ON)
    add_subdirectory("${_hc_libdeflate_dir}" EXCLUDE_FROM_ALL)
    target_link_libraries(docucraft_core PRIVATE libdeflate::libdeflate_static)
    target_compile_definitions(docucraft_core PRIVATE DOCUCRAFT_HAS_LIBDEFLATE=1)
    message(STATUS "Flate: libdeflate (${_hc_libdeflate_dir})")
elseif(DOCUCRAFT_NEEDS_JPEG_ENCODER)
    message(STATUS "Flate: libdeflate not found; using MuPDF zlib when PDFIN is on")
endif()

# ── libwebp (WebP pictures: comic archives, EPUB, MOBI) ─────────────────
# Only src/{dec,dsp,utils,webp} of libwebp 1.6.0 are vendored (see
# third_party/libwebp/DOCUCRAFT_VENDOR.txt) and the decoder sources are built
# here, not through libwebp's CMake (it would FORCE CMAKE_BUILD_TYPE, add
# install/export rules and -Wall to the tree). Without HAVE_CONFIG_H libwebp
# picks its SIMD code from the compiler's own macros: SSE2 on x86_64, NEON on
# arm64. No feature flag: like libdeflate, the three targets pick it up from
# the shared tree.
if(DOCUCRAFT_WEBP)
    enable_language(C)
    set(_hc_webp_src "${_hc_libwebp_dir}/src")
    add_library(hc_webpdecoder STATIC
        ${_hc_webp_src}/dec/alpha_dec.c
        ${_hc_webp_src}/dec/buffer_dec.c
        ${_hc_webp_src}/dec/frame_dec.c
        ${_hc_webp_src}/dec/idec_dec.c
        ${_hc_webp_src}/dec/io_dec.c
        ${_hc_webp_src}/dec/quant_dec.c
        ${_hc_webp_src}/dec/tree_dec.c
        ${_hc_webp_src}/dec/vp8_dec.c
        ${_hc_webp_src}/dec/vp8l_dec.c
        ${_hc_webp_src}/dec/webp_dec.c
        ${_hc_webp_src}/dsp/alpha_processing.c
        ${_hc_webp_src}/dsp/cpu.c
        ${_hc_webp_src}/dsp/dec.c
        ${_hc_webp_src}/dsp/dec_clip_tables.c
        ${_hc_webp_src}/dsp/filters.c
        ${_hc_webp_src}/dsp/lossless.c
        ${_hc_webp_src}/dsp/rescaler.c
        ${_hc_webp_src}/dsp/upsampling.c
        ${_hc_webp_src}/dsp/yuv.c
        ${_hc_webp_src}/dsp/alpha_processing_sse2.c
        ${_hc_webp_src}/dsp/dec_sse2.c
        ${_hc_webp_src}/dsp/filters_sse2.c
        ${_hc_webp_src}/dsp/lossless_sse2.c
        ${_hc_webp_src}/dsp/rescaler_sse2.c
        ${_hc_webp_src}/dsp/upsampling_sse2.c
        ${_hc_webp_src}/dsp/yuv_sse2.c
        ${_hc_webp_src}/dsp/alpha_processing_sse41.c
        ${_hc_webp_src}/dsp/dec_sse41.c
        ${_hc_webp_src}/dsp/lossless_sse41.c
        ${_hc_webp_src}/dsp/upsampling_sse41.c
        ${_hc_webp_src}/dsp/yuv_sse41.c
        ${_hc_webp_src}/dsp/lossless_avx2.c
        ${_hc_webp_src}/dsp/alpha_processing_neon.c
        ${_hc_webp_src}/dsp/dec_neon.c
        ${_hc_webp_src}/dsp/filters_neon.c
        ${_hc_webp_src}/dsp/lossless_neon.c
        ${_hc_webp_src}/dsp/rescaler_neon.c
        ${_hc_webp_src}/dsp/upsampling_neon.c
        ${_hc_webp_src}/dsp/yuv_neon.c
        ${_hc_webp_src}/utils/bit_reader_utils.c
        ${_hc_webp_src}/utils/color_cache_utils.c
        ${_hc_webp_src}/utils/filters_utils.c
        ${_hc_webp_src}/utils/huffman_utils.c
        ${_hc_webp_src}/utils/palette.c
        ${_hc_webp_src}/utils/quant_levels_dec_utils.c
        ${_hc_webp_src}/utils/rescaler_utils.c
        ${_hc_webp_src}/utils/random_utils.c
        ${_hc_webp_src}/utils/thread_utils.c
        ${_hc_webp_src}/utils/utils.c
    )
    # Sources include "src/dec/..." from the libwebp root; callers use <webp/decode.h>.
    target_include_directories(hc_webpdecoder
        PRIVATE "${_hc_libwebp_dir}"
        PUBLIC  "${_hc_webp_src}")
    target_link_libraries(docucraft_core PRIVATE hc_webpdecoder)
    target_compile_definitions(docucraft_core PRIVATE DOCUCRAFT_HAS_WEBP=1)
    if(DOCUCRAFT_NEEDS_JPEG_ENCODER)
        target_compile_definitions(docucraft_core PRIVATE DOCUCRAFT_HAS_EPUB_WEBP=1)
    endif()
    message(STATUS "WebP: libwebp decoder (${_hc_libwebp_dir})")
else()
    message(STATUS "WebP: third_party/libwebp not found; WebP pictures are not decoded")
endif()

# ── OCR (PP-OCRv5 mobile on ncnn, ocr/ppocr.cpp) ────────────────────────
# Text layer for PDF raster pages without one. Prebuilt ncnn per target in
# third_party/ncnn/<target>/{include,lib}: arm64-v8a from the official
# ncnn-*-android.zip (static), linux-x86_64 from ncnn-*-ubuntu-2204-shared.zip
# (local CLI tests, not synced), mingw-x86_64 when someone builds one. No
# feature flag: a target without its directory compiles the stub and the
# pdfOcr option logs that OCR is unavailable. The ncnn CMake package is not
# used because it adds -fno-rtti/-fno-exceptions to every consumer.
target_sources(docucraft_core PRIVATE core/ocr/ppocr.cpp)
# PDF page OCR pass, cache and structured-text injection (MuPDF).
target_sources(docucraft_core PRIVATE core/ocr/pdf_ocr.cpp)
set(_hc_ncnn_root "${CMAKE_CURRENT_SOURCE_DIR}/third_party/ncnn")
set(_hc_ppocr_dir "${CMAKE_CURRENT_SOURCE_DIR}/third_party/ppocr")
set(_hc_ncnn_target "")
if(ANDROID OR CMAKE_ANDROID_ARCH_ABI)
    if(CMAKE_ANDROID_ARCH_ABI)
        set(_hc_ncnn_target "${CMAKE_ANDROID_ARCH_ABI}")
    else()
        set(_hc_ncnn_target "${ANDROID_ABI}")
    endif()
elseif(MINGW)
    set(_hc_ncnn_target "mingw-x86_64")
elseif(CMAKE_SYSTEM_NAME STREQUAL "Linux" AND CMAKE_SYSTEM_PROCESSOR MATCHES "x86_64|AMD64")
    set(_hc_ncnn_target "linux-x86_64")
endif()
set(_hc_ncnn_lib "")
if(_hc_ncnn_target)
    set(_ncnn_names libncnn.a)
    if(NOT ANDROID)
        list(APPEND _ncnn_names libncnn.so.1)
    endif()
    foreach(_cand IN LISTS _ncnn_names)
        if(NOT _hc_ncnn_lib AND EXISTS "${_hc_ncnn_root}/${_hc_ncnn_target}/lib/${_cand}")
            set(_hc_ncnn_lib "${_hc_ncnn_root}/${_hc_ncnn_target}/lib/${_cand}")
        endif()
    endforeach()
endif()
if(_hc_ncnn_lib)
    target_sources(docucraft_core PRIVATE core/ocr/ppocr_models.cpp)
    set(_hc_ppocr_models
        "${_hc_ppocr_dir}/PP_OCRv5_mobile_det.ncnn.param"
        "${_hc_ppocr_dir}/PP_OCRv5_mobile_det.ncnn.bin"
        "${_hc_ppocr_dir}/PP_OCRv5_mobile_rec.ncnn.param"
        "${_hc_ppocr_dir}/PP_OCRv5_mobile_rec.ncnn.bin")
    foreach(model IN ITEMS ${_hc_ppocr_models} "${_hc_ppocr_dir}/ppocrv5_dict.h")
        if(NOT EXISTS "${model}")
            message(FATAL_ERROR "Incomplete OCR assets: ${model}. Run scripts/setup_deps.py.")
        endif()
    endforeach()
    set_source_files_properties(core/ocr/ppocr_models.cpp PROPERTIES
        COMPILE_DEFINITIONS "DOCUCRAFT_PPOCR_DIR=\"${_hc_ppocr_dir}\""
        OBJECT_DEPENDS "${_hc_ppocr_models}")
    target_include_directories(docucraft_core PRIVATE
        "${_hc_ncnn_root}/${_hc_ncnn_target}/include/ncnn" "${_hc_ppocr_dir}")
    target_compile_definitions(docucraft_core PUBLIC DOCUCRAFT_HAS_OCR=1)
    message(STATUS "DOCUCRAFT_HAS_OCR=1")
    target_link_libraries(docucraft_core PUBLIC "${_hc_ncnn_lib}")
    if(ANDROID OR CMAKE_ANDROID_ARCH_ABI)
        # Static OpenMP from the NDK: the plugin host loads no second .so.
        target_link_options(docucraft_core INTERFACE -fopenmp -static-openmp)
        target_link_libraries(docucraft_core PUBLIC android log)
    elseif(_hc_ncnn_lib MATCHES "\\.a$")
        find_package(OpenMP)
        if(OpenMP_CXX_FOUND)
            target_link_libraries(docucraft_core PUBLIC OpenMP::OpenMP_CXX)
        endif()
    endif()
    message(STATUS "OCR: ncnn ${_hc_ncnn_lib}")
else()
    if(DOCUCRAFT_REQUIRE_OCR)
        message(FATAL_ERROR "OCR required: missing ncnn or PP-OCRv5 for ${_hc_ncnn_target}")
    endif()
    message(STATUS "OCR: no ncnn library for '${_hc_ncnn_target}'; pdfOcr unavailable")
endif()

# ── minizip-ng (M5/M6/COMIC) ─────────────────────────────────────────────
# The MuPDF text engine reads EPUB font resources even with the legacy
# EPUB parser disabled.
if(DOCUCRAFT_EPUB OR DOCUCRAFT_COMIC OR DOCUCRAFT_DOCX OR DOCUCRAFT_TEXT_MODE)
    set(MZ_FETCH_LIBS OFF CACHE BOOL "" FORCE)
    set(MZ_BUILD_TESTS OFF CACHE BOOL "" FORCE)
    set(MZ_BZIP2 OFF CACHE BOOL "" FORCE)
    set(MZ_LZMA OFF CACHE BOOL "" FORCE)
    set(MZ_ZSTD OFF CACHE BOOL "" FORCE)
    set(MZ_OPENSSL OFF CACHE BOOL "" FORCE)
    set(MZ_LIBBSD OFF CACHE BOOL "" FORCE)
    set(MZ_PKCRYPT OFF CACHE BOOL "" FORCE)
    set(MZ_WZAES OFF CACHE BOOL "" FORCE)
    set(MZ_ICONV OFF CACHE BOOL "" FORCE)
    set(MZ_COMPAT ON CACHE BOOL "" FORCE)
    FetchContent_Declare(
        minizip_ng
        SOURCE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/minizip-ng"
    )
    FetchContent_MakeAvailable(minizip_ng)
    target_sources(docucraft_core PRIVATE core/util/zip_reader.cpp)
    target_link_libraries(docucraft_core PRIVATE MINIZIP::minizip)
endif()

if(DOCUCRAFT_DITHER)
    target_compile_definitions(docucraft_core PRIVATE DOCUCRAFT_HAS_DITHER=1)
    target_include_directories(docucraft_core PRIVATE ${stb_SOURCE_DIR})
endif()
if(DOCUCRAFT_TEXT_MODE AND DOCUCRAFT_VERTICAL_LAYOUT)
    target_compile_definitions(docucraft_core PRIVATE DOCUCRAFT_HAS_VERTICAL_LAYOUT=1)
endif()
if(DOCUCRAFT_COMIC)
    target_compile_definitions(docucraft_core PRIVATE DOCUCRAFT_HAS_COMIC=1)
endif()
if(DOCUCRAFT_MOBI)
    target_compile_definitions(docucraft_core PRIVATE DOCUCRAFT_HAS_MOBI=1)
    target_link_libraries(docucraft_core PRIVATE pugixml::pugixml)
endif()
if(DOCUCRAFT_EPUB)
    target_compile_definitions(docucraft_core PRIVATE DOCUCRAFT_HAS_EPUB=1)
    target_link_libraries(docucraft_core PRIVATE pugixml::pugixml)
endif()
if(DOCUCRAFT_DOCX)
    target_compile_definitions(docucraft_core PRIVATE DOCUCRAFT_HAS_DOCX=1)
    target_link_libraries(docucraft_core PRIVATE pugixml::pugixml)
endif()

target_compile_definitions(docucraft_core PRIVATE DOCUCRAFT_HAS_PDFIN=1)
target_include_directories(docucraft_core PRIVATE ${MUPDF_INCLUDE})
target_link_libraries(docucraft_core PRIVATE ${MUPDF_LIB} ${MUPDF_THIRD_LIB})
# The bundled MuPDF third-party library and the text engine both provide FreeType.
target_link_options(docucraft_core INTERFACE "-Wl,--allow-multiple-definition")
if(DOCUCRAFT_TEXT_MODE AND DOCUCRAFT_PARALLEL)
    target_compile_definitions(docucraft_core PRIVATE DOCUCRAFT_HAS_PARALLEL=1)
    find_package(Threads REQUIRED)
    target_link_libraries(docucraft_core PRIVATE Threads::Threads)
endif()

if(DOCUCRAFT_BUILD_CLI)
    add_subdirectory(cli)
endif()
if(DOCUCRAFT_BUILD_TESTS)
    enable_testing()
    add_subdirectory(tests)
    add_subdirectory(gui/tests)
endif()
if(DOCUCRAFT_BUILD_GUI)
    add_subdirectory(gui)
endif()

# See DOCUCRAFT_OPTIMIZE_ALL_CONFIGS above. Walks every directory added from
# here (FetchContent deps and libdeflate included) and appends -O2 to each
# compiled target for configurations other than the release ones. Target
# COMPILE_OPTIONS land after CMAKE_<LANG>_FLAGS_<CONFIG> on the command line,
# so this -O2 wins over the toolchain's -O0 regardless of how the toolchain
# file assembles its flags.
set(docucraft_optimization "$<$<NOT:$<OR:$<CONFIG:Release>,$<CONFIG:RelWithDebInfo>,$<CONFIG:MinSizeRel>>>:-O2>")
function(docucraft_optimize_tree dir)
    get_property(_targets DIRECTORY "${dir}" PROPERTY BUILDSYSTEM_TARGETS)
    foreach(_t IN LISTS _targets)
        get_target_property(_type ${_t} TYPE)
        if(_type MATCHES "STATIC_LIBRARY|SHARED_LIBRARY|MODULE_LIBRARY|OBJECT_LIBRARY|EXECUTABLE")
            target_compile_options(${_t} PRIVATE "${docucraft_optimization}")
        endif()
    endforeach()
    get_property(_subs DIRECTORY "${dir}" PROPERTY SUBDIRECTORIES)
    foreach(_s IN LISTS _subs)
        docucraft_optimize_tree("${_s}")
    endforeach()
endfunction()
if(DOCUCRAFT_OPTIMIZE_ALL_CONFIGS)
    docucraft_optimize_tree("${CMAKE_CURRENT_SOURCE_DIR}")
    # The Android JNI library is declared by the parent project.
    target_compile_options(docucraft_core INTERFACE "${docucraft_optimization}")
endif()
