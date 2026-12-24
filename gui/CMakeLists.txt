if(NOT MINGW)
    message(FATAL_ERROR "The desktop GUI requires MinGW-w64")
endif()

set(imgui_dir "${CMAKE_CURRENT_SOURCE_DIR}/../third_party/imgui")
add_executable(docucraft-gui WIN32
    docucraft.rc main.cpp app_state.cpp cli_args.cpp cli_runner.cpp
    win32_platform.cpp ui_main.cpp ui_convert.cpp ui_pdf.cpp ui_comic.cpp
    ui_companion.cpp companion_server.cpp companion_protocol.cpp localsend_client.cpp
    ${imgui_dir}/imgui.cpp
    ${imgui_dir}/imgui_draw.cpp
    ${imgui_dir}/imgui_tables.cpp
    ${imgui_dir}/imgui_widgets.cpp
    ${imgui_dir}/backends/imgui_impl_win32.cpp
    ${imgui_dir}/backends/imgui_impl_opengl3.cpp
    ${imgui_dir}/misc/cpp/imgui_stdlib.cpp)
target_compile_definitions(docucraft-gui PRIVATE NOMINMAX WIN32_LEAN_AND_MEAN)
target_include_directories(docucraft-gui PRIVATE . ../core/include
    ${imgui_dir} ${imgui_dir}/backends ${imgui_dir}/misc/cpp)
target_link_libraries(docucraft-gui PRIVATE nlohmann_json::nlohmann_json
    shell32 opengl32 dwmapi comdlg32 ole32 oleaut32 gdi32 advapi32
    winhttp bcrypt ws2_32 iphlpapi)
if(TARGET docucraft-cli)
    add_dependencies(docucraft-gui docucraft-cli)
endif()
set(sample_assets_dir "${CMAKE_CURRENT_SOURCE_DIR}/../android/app/src/main/assets")
foreach(sample_pdf sample_paper.pdf sample_comic.pdf)
    if(EXISTS "${sample_assets_dir}/${sample_pdf}")
        add_custom_command(TARGET docucraft-gui POST_BUILD
            COMMAND ${CMAKE_COMMAND} -E make_directory "$<TARGET_FILE_DIR:docucraft-gui>/samples"
            COMMAND ${CMAKE_COMMAND} -E copy_if_different
                "${sample_assets_dir}/${sample_pdf}"
                "$<TARGET_FILE_DIR:docucraft-gui>/samples/${sample_pdf}")
    endif()
endforeach()
if(NOT DOCUCRAFT_BUILD_TESTS)
    add_subdirectory(tests EXCLUDE_FROM_ALL)
endif()
