add_executable(gui_contracts contracts.cpp
    ../app_state.cpp ../cli_args.cpp ../cli_runner.cpp
    ../companion_protocol.cpp ../localsend_client.cpp)
target_include_directories(gui_contracts PRIVATE .. ../../core/include)
target_link_libraries(gui_contracts PRIVATE nlohmann_json::nlohmann_json)
if(DOCUCRAFT_BUILD_TESTS)
    add_test(NAME gui_contracts COMMAND gui_contracts)
endif()

if(MINGW)
    target_compile_definitions(gui_contracts PRIVATE NOMINMAX WIN32_LEAN_AND_MEAN)
    target_link_libraries(gui_contracts PRIVATE ws2_32 iphlpapi winhttp bcrypt)
    add_executable(gui_companion_tests listener.cpp ../companion_server.cpp
        ../companion_protocol.cpp ../app_state.cpp ../cli_args.cpp ../cli_runner.cpp)
    target_include_directories(gui_companion_tests PRIVATE .. ../../core/include)
    target_compile_definitions(gui_companion_tests PRIVATE NOMINMAX WIN32_LEAN_AND_MEAN)
    target_link_libraries(gui_companion_tests PRIVATE ws2_32 bcrypt shell32 ole32 oleaut32
        nlohmann_json::nlohmann_json)
    add_executable(gui_process_tests process.cpp ../app_state.cpp ../cli_runner.cpp)
    target_include_directories(gui_process_tests PRIVATE .. ../../core/include)
    target_compile_definitions(gui_process_tests PRIVATE NOMINMAX WIN32_LEAN_AND_MEAN)
    target_link_libraries(gui_process_tests PRIVATE shell32 bcrypt nlohmann_json::nlohmann_json)
    if(DOCUCRAFT_BUILD_TESTS)
        add_test(NAME gui_companion_tests COMMAND gui_companion_tests)
        add_test(NAME gui_process_tests COMMAND gui_process_tests)
    endif()
endif()
