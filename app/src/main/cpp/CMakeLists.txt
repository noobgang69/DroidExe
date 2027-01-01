cmake_minimum_required(VERSION 3.22.1)
project(droidexe_native LANGUAGES C CXX)

find_library(log-lib log)
find_library(android-lib android)
find_library(vulkan-lib vulkan)

add_library(droidexe_native SHARED
    droidexe_native.cpp
    cpu_affinity.c
    process_bridge.cpp
    x11_surface_bridge.cpp
)

target_include_directories(droidexe_native PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})

# 16KB ELF page alignment readiness for Android 15+ devices
target_link_options(droidexe_native PRIVATE "-Wl,-z,max-page-size=16384")

target_link_libraries(droidexe_native
    ${log-lib}
    ${android-lib}
    ${vulkan-lib}
)
