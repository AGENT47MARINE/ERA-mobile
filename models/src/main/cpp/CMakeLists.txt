# The on-phone model runtime (PLAN.md §7): llama.cpp built from third_party/llama.cpp, CPU only, arm64.
# Nothing is downloaded at build time: KleidiAI and OpenMP (which fetch code) are off; ggml uses its own threads.
cmake_minimum_required(VERSION 3.22.1)
project(era_llm C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)        # one .so: libera_llm.so
set(LLAMA_BUILD_COMMON ON CACHE BOOL "" FORCE)        # json_schema_to_grammar
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)            # the app has no internet permission
set(LLAMA_SUBPROCESS OFF CACHE BOOL "" FORCE)
set(LLAMA_LLGUIDANCE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE ON CACHE BOOL "" FORCE)
# pictures and sound (reel pipeline design §6.3): the standalone mtmd library, no video helper (it would call ffmpeg)
set(LLAMA_BUILD_MTMD ON CACHE BOOL "" FORCE)
set(MTMD_VIDEO OFF CACHE BOOL "" FORCE)
# Armv8.2 with dot product: every arm64 phone that runs Android 12+ at a usable speed has it
set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)

set(LLAMA_SRC ${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/llama.cpp)
add_subdirectory(${LLAMA_SRC} build-llama)

add_library(era_llm SHARED era_llm.cpp)
target_include_directories(era_llm PRIVATE ${LLAMA_SRC}/include ${LLAMA_SRC}/common ${LLAMA_SRC}/ggml/include ${LLAMA_SRC}/tools/mtmd)
target_link_libraries(era_llm PRIVATE llama llama-common mtmd android log)
# 16 KB pages (Android 15+): unaligned native code runs in compatibility mode or not at all
target_link_options(era_llm PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,--gc-sections" "-Wl,--exclude-libs,ALL")
target_compile_options(era_llm PRIVATE -O3 -ffunction-sections -fdata-sections -fvisibility=hidden)
