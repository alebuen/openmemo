cmake_minimum_required(VERSION 3.22)
project(openmemo_whisper C CXX)

# Always optimize: an unoptimized ggml build is about ten times slower, even in debug APKs.
set(CMAKE_BUILD_TYPE Release)

# whisper.cpp is downloaded at a pinned release instead of being copied into the repo.
include(FetchContent)
FetchContent_Declare(
    whisper
    URL https://github.com/ggml-org/whisper.cpp/archive/refs/tags/v1.9.6.tar.gz
    URL_HASH SHA256=7ab15dc88022d2425ad94dcffd8abbf1b6d7018089b4e48d6b40780738e0b445
)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
# Pixel-class CPUs: half-precision and dot-product instructions make Whisper several times faster.
set(GGML_CPU_ARM_ARCH "armv8.2-a+fp16+dotprod" CACHE STRING "" FORCE)
FetchContent_MakeAvailable(whisper)

add_library(openmemo_whisper SHARED whisper_jni.cpp)
target_link_libraries(openmemo_whisper whisper log android)
# Android 15+ devices may use 16 KB memory pages; native libraries must be aligned for them.
target_link_options(openmemo_whisper PRIVATE "-Wl,-z,max-page-size=16384")
