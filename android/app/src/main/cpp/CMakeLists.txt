cmake_minimum_required(VERSION 3.22)
project(DocuCraftPlugin LANGUAGES C CXX)

# AGP invokes Ninja directly. Keep the memory-intensive debug compilation bounded.
set_property(GLOBAL PROPERTY JOB_POOLS android_build=3)
set(CMAKE_JOB_POOL_COMPILE android_build)
set(CMAKE_JOB_POOL_LINK android_build)

get_filename_component(DOCUCRAFT_ROOT "${CMAKE_CURRENT_LIST_DIR}/../../../../.." ABSOLUTE)
add_subdirectory("${DOCUCRAFT_ROOT}" core)

add_library(docucraft_jni SHARED jni_bridge.cpp)
target_compile_features(docucraft_jni PRIVATE cxx_std_17)
target_include_directories(docucraft_jni PRIVATE "${DOCUCRAFT_ROOT}/core")
target_compile_definitions(docucraft_jni PRIVATE $<$<CONFIG:Debug>:DOCUCRAFT_PREVIEW_TRACE=1>)
target_link_options(docucraft_jni PRIVATE "-Wl,--allow-multiple-definition")
target_link_libraries(docucraft_jni PRIVATE docucraft_core android jnigraphics log z)
