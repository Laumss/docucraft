function(docucraft_test name)
    add_executable(${name} ${name}.cpp)
    target_link_libraries(${name} PRIVATE docucraft_core nlohmann_json::nlohmann_json)
    target_include_directories(${name} PRIVATE "${PROJECT_SOURCE_DIR}/core" "${MUPDF_INCLUDE}")
    target_compile_options(${name} PRIVATE -UNDEBUG)
    add_test(NAME ${name} COMMAND ${name} ${ARGN})
endfunction()

foreach(test IN ITEMS
    bilingual_parser epub_footnotes night_invert page_background page_order
    pdf_columns pdf_line_spacing pdf_reading_order pdf_tables pdf_text_gaps
    pdf_tone_layers pdf_vertical_rules pwg ruling_pattern stroke_expand
    text_normalizer text_render mermaid_chart zh_convert cancel_in_flight sample_preview document_preview)
    docucraft_test(${test}_test)
endforeach()

set_tests_properties(cancel_in_flight_test PROPERTIES TIMEOUT 120)
if(DOCUCRAFT_COMIC)
    target_compile_definitions(cancel_in_flight_test PRIVATE DOCUCRAFT_HAS_COMIC=1)
    target_compile_definitions(document_preview_test PRIVATE DOCUCRAFT_HAS_COMIC=1)
    target_compile_definitions(page_order_test PRIVATE DOCUCRAFT_HAS_COMIC=1)
endif()
if(DOCUCRAFT_EPUB AND DOCUCRAFT_COMIC)
    target_compile_definitions(document_preview_test PRIVATE DOCUCRAFT_TEST_EPUB=1)
endif()

find_package(Python3 REQUIRED COMPONENTS Interpreter)
if(NOT TARGET docucraft-cli)
    message(FATAL_ERROR "The PDF reflow test requires DOCUCRAFT_BUILD_CLI=ON")
endif()
add_executable(streaming_pdf_writer_test streaming_pdf_writer_test.cpp)
target_link_libraries(streaming_pdf_writer_test PRIVATE docucraft_core)
target_include_directories(streaming_pdf_writer_test PRIVATE "${PROJECT_SOURCE_DIR}/core")
set(driver "${CMAKE_CURRENT_SOURCE_DIR}/run_pdf_regression.py")
add_test(NAME streaming_pdf_writer_test COMMAND "${Python3_EXECUTABLE}" "${driver}"
         writer $<TARGET_FILE:streaming_pdf_writer_test>)
add_test(NAME verify_pdf_reflow_seams COMMAND "${Python3_EXECUTABLE}" "${driver}"
         seams $<TARGET_FILE:docucraft-cli>)
add_test(NAME pdf_raster_two_up COMMAND "${Python3_EXECUTABLE}" "${driver}"
         two-up $<TARGET_FILE:docucraft-cli>)

add_executable(encode_failure_test encode_failure_test.cpp)
target_link_libraries(encode_failure_test PRIVATE docucraft_core)
target_include_directories(encode_failure_test PRIVATE "${PROJECT_SOURCE_DIR}/core")
add_test(NAME raster_encode_failure COMMAND "${Python3_EXECUTABLE}" "${driver}"
         encode $<TARGET_FILE:encode_failure_test>)
if(DOCUCRAFT_COMIC AND DOCUCRAFT_DITHER)
    add_test(NAME comic_encode_failure COMMAND "${Python3_EXECUTABLE}" "${driver}"
             comic $<TARGET_FILE:encode_failure_test>)
endif()

add_executable(raster_reflow_region_cache_test raster_reflow_region_cache_test.cpp)
target_link_libraries(raster_reflow_region_cache_test PRIVATE docucraft_core)
target_include_directories(raster_reflow_region_cache_test PRIVATE "${PROJECT_SOURCE_DIR}/core")
add_test(NAME raster_reflow_region_cache_test COMMAND "${Python3_EXECUTABLE}" "${driver}"
         regions $<TARGET_FILE:raster_reflow_region_cache_test>)

if(DOCUCRAFT_DOCX AND DOCUCRAFT_VERTICAL_LAYOUT)
    docucraft_test(docx_parser_test)
    if(NOT DOCUCRAFT_COMIC)
        target_sources(docx_parser_test PRIVATE "${PROJECT_SOURCE_DIR}/core/util/zip_writer.cpp")
        target_link_libraries(docx_parser_test PRIVATE MINIZIP::minizip)
    endif()
endif()
if(DOCUCRAFT_EPUB OR DOCUCRAFT_MOBI)
    docucraft_test(html_normalizer_test)
    target_link_libraries(html_normalizer_test PRIVATE pugixml::pugixml)
endif()
if(DOCUCRAFT_MOBI)
    docucraft_test(palmdb_test)
    if(DOCUCRAFT_COMIC AND DOCUCRAFT_VERTICAL_LAYOUT)
        docucraft_test(ebook_mobi_parser_test)
    endif()
endif()

docucraft_test(pdf_formula_and_reflow_test)
docucraft_test(bilingual_columns_and_inline_test)
if(DOCUCRAFT_EPUB OR DOCUCRAFT_MOBI)
    target_compile_definitions(bilingual_columns_and_inline_test PRIVATE DOCUCRAFT_TEST_HTML=1)
endif()
if(DOCUCRAFT_VERTICAL_LAYOUT)
    target_compile_definitions(bilingual_columns_and_inline_test PRIVATE DOCUCRAFT_TEST_VERTICAL=1)
endif()
if(DOCUCRAFT_EPUB AND DOCUCRAFT_COMIC)
    target_compile_definitions(bilingual_columns_and_inline_test PRIVATE DOCUCRAFT_TEST_EPUB=1)
endif()

if(DOCUCRAFT_DOCX AND DOCUCRAFT_MOBI AND DOCUCRAFT_COMIC AND DOCUCRAFT_PRINT AND DOCUCRAFT_DITHER)
    add_test(NAME cli_contract_test COMMAND "${Python3_EXECUTABLE}"
             "${CMAKE_CURRENT_SOURCE_DIR}/cli_contract_test.py" $<TARGET_FILE:docucraft-cli>)
    set_tests_properties(cli_contract_test PROPERTIES TIMEOUT 100
                         ENVIRONMENT "DOCUCRAFT_HAS_OCR=$<BOOL:${_hc_ncnn_lib}>")
endif()
