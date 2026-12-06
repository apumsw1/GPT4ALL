cmake_minimum_required(VERSION 3.22.1)

project(gpt4all_android VERSION 1.0.0 LANGUAGES C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)
set(CMAKE_CXX_STANDARD 23)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

find_library(ANDROID_LOG_LIB log)
find_library(ANDROID_LIB android)

set(LLAMA_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/llama.cpp-mainline")
set(GPT4ALL_SRC_DIR "${CMAKE_CURRENT_SOURCE_DIR}/src")
set(GPT4ALL_INC_DIR "${CMAKE_CURRENT_SOURCE_DIR}/include/gpt4all-backend")

set(GGML_COMMON_DEFS
    _XOPEN_SOURCE=600
    _GNU_SOURCE
    GGML_SCHED_MAX_COPIES=4
    GGML_USE_LLAMAFILE
)

set(GGML_OPT_FLAGS
    $<$<CONFIG:Release>:-O3>
    $<$<CONFIG:RelWithDebInfo>:-O2>
    -ffunction-sections
    -fdata-sections
)

# 1. Upstream pinned ggml (from nomic-ai/llama.cpp commit 11f734c3b0334dbae4823b4a7467764e447fc6d6)
add_library(ggml-cpu OBJECT
    ${LLAMA_DIR}/ggml/include/ggml.h
    ${LLAMA_DIR}/ggml/include/ggml-alloc.h
    ${LLAMA_DIR}/ggml/include/ggml-backend.h
    ${LLAMA_DIR}/ggml/src/ggml.c
    ${LLAMA_DIR}/ggml/src/ggml-alloc.c
    ${LLAMA_DIR}/ggml/src/ggml-backend.c
    ${LLAMA_DIR}/ggml/src/ggml-quants.c
    ${LLAMA_DIR}/ggml/src/ggml-quants.h
    ${LLAMA_DIR}/ggml/src/ggml-aarch64.c
    ${LLAMA_DIR}/ggml/src/ggml-aarch64.h
    ${LLAMA_DIR}/ggml/src/llamafile/sgemm.h
    ${LLAMA_DIR}/ggml/src/llamafile/sgemm.cpp
)

target_include_directories(ggml-cpu
    PUBLIC
        ${LLAMA_DIR}/ggml/include
    PRIVATE
        ${LLAMA_DIR}/ggml/src
)

target_compile_definitions(ggml-cpu PRIVATE ${GGML_COMMON_DEFS})
target_compile_options(ggml-cpu PRIVATE ${GGML_OPT_FLAGS})
set_target_properties(ggml-cpu PROPERTIES C_STANDARD 11 CXX_STANDARD 17)

# 2. Upstream pinned llama.cpp-mainline static core
add_library(llama-mainline-cpu STATIC
    $<TARGET_OBJECTS:ggml-cpu>
    ${LLAMA_DIR}/include/llama.h
    ${LLAMA_DIR}/src/llama.cpp
    ${LLAMA_DIR}/src/llama-grammar.cpp
    ${LLAMA_DIR}/src/llama-sampling.cpp
    ${LLAMA_DIR}/src/llama-vocab.cpp
    ${LLAMA_DIR}/src/unicode.cpp
    ${LLAMA_DIR}/src/unicode-data.cpp
)

target_include_directories(llama-mainline-cpu
    PUBLIC
        ${LLAMA_DIR}/include
        ${LLAMA_DIR}/ggml/include
    PRIVATE
        ${LLAMA_DIR}/src
        ${LLAMA_DIR}/ggml/src
)

target_compile_definitions(llama-mainline-cpu PRIVATE ${GGML_COMMON_DEFS})
target_compile_options(llama-mainline-cpu PRIVATE ${GGML_OPT_FLAGS})
set_target_properties(llama-mainline-cpu PROPERTIES CXX_STANDARD 17)

# 3. Upstream GPT4All LLamaModel implementation shared library (discovered by llmodel via dlopen)
add_library(llamamodel-mainline-cpu SHARED
    ${GPT4ALL_SRC_DIR}/llamamodel.cpp
    ${GPT4ALL_SRC_DIR}/llmodel_shared.cpp
)

target_include_directories(llamamodel-mainline-cpu
    PRIVATE
        ${GPT4ALL_SRC_DIR}
        ${GPT4ALL_INC_DIR}
        ${LLAMA_DIR}/include
        ${LLAMA_DIR}/ggml/include
)

target_compile_definitions(llamamodel-mainline-cpu
    PRIVATE
        GGML_BUILD_VARIANT="cpu"
        LLAMA_VERSIONS=>=3
        LLAMA_DATE=999999
)

target_compile_options(llamamodel-mainline-cpu PRIVATE ${GGML_OPT_FLAGS})
target_link_libraries(llamamodel-mainline-cpu
    PRIVATE
        llama-mainline-cpu
        ${ANDROID_LOG_LIB}
)

# 4. Upstream GPT4All llmodel dispatcher shared library
add_library(llmodel SHARED
    ${GPT4ALL_SRC_DIR}/dlhandle.cpp
    ${GPT4ALL_SRC_DIR}/llmodel.cpp
    ${GPT4ALL_SRC_DIR}/llmodel_c.cpp
    ${GPT4ALL_SRC_DIR}/llmodel_shared.cpp
)

target_include_directories(llmodel
    PUBLIC
        ${CMAKE_CURRENT_SOURCE_DIR}/include
    PRIVATE
        ${GPT4ALL_SRC_DIR}
        ${GPT4ALL_INC_DIR}
)

target_compile_definitions(llmodel
    PRIVATE
        LIB_FILE_EXT=".so"
)

target_compile_options(llmodel PRIVATE ${GGML_OPT_FLAGS})
target_link_libraries(llmodel
    PRIVATE
        dl
        ${ANDROID_LOG_LIB}
)

# 5. Android JNI bridge library
add_library(gpt4all_jni SHARED
    native-lib.cpp
    gpt4all_jni.cpp
)

target_include_directories(gpt4all_jni
    PRIVATE
        ${CMAKE_CURRENT_SOURCE_DIR}/include
        ${GPT4ALL_INC_DIR}
)

target_compile_options(gpt4all_jni PRIVATE ${GGML_OPT_FLAGS})
target_link_libraries(gpt4all_jni
    PRIVATE
        llmodel
        ${ANDROID_LOG_LIB}
        ${ANDROID_LIB}
)
