# cohere-cli: transcribe.cpp with the one model family tl;dh uses, for the CPU only. Built by
# scripts/build-cohere-android.sh for phones and by scripts/test-cohere.sh for this computer.
cmake_minimum_required(VERSION 3.22)
project(cohere-cli LANGUAGES C CXX)

# The pinned and patched source, see source.sh.
set(TRANSCRIBE_DIR "" CACHE PATH "transcribe.cpp")

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_RUNTIME_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/bin")

# As transcribe.cpp sets them for its static build. GGML_CPU_ARM_ARCH comes from the build script.
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_CCACHE OFF CACHE BOOL "" FORCE)
set(GGML_BLAS OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE ON CACHE BOOL "" FORCE)

# Each function in a section of its own, so that the linker drops what is never called.
add_compile_options(-ffunction-sections -fdata-sections -fvisibility=hidden)
add_subdirectory("${TRANSCRIBE_DIR}/ggml" ggml)

set(SRC "${TRANSCRIBE_DIR}/src")
add_executable(cohere-cli
    src/main.cpp
    ${SRC}/transcribe.cpp
    ${SRC}/transcribe-arch.cpp
    ${SRC}/transcribe-asr.cpp
    ${SRC}/transcribe-backend.cpp
    ${SRC}/transcribe-batch-util.cpp
    ${SRC}/transcribe-debug.cpp
    ${SRC}/transcribe-env.cpp
    ${SRC}/transcribe-flash-policy.cpp
    ${SRC}/transcribe-load-common.cpp
    ${SRC}/transcribe-loader.cpp
    ${SRC}/transcribe-mel.cpp
    ${SRC}/transcribe-meta.cpp
    ${SRC}/transcribe-mmap.cpp
    ${SRC}/transcribe-model.cpp
    ${SRC}/transcribe-prompting.cpp
    ${SRC}/transcribe-tokenizer.cpp
    ${SRC}/transcribe-unicode.cpp
    ${SRC}/transcribe-unicode-data.cpp
    ${SRC}/transcribe-weights-util.cpp
    ${SRC}/conformer/conformer.cpp
    ${SRC}/arch/cohere_v2/align.cpp
    ${SRC}/arch/cohere_v2/capabilities.cpp
    ${SRC}/arch/cohere_v2/decoder.cpp
    ${SRC}/arch/cohere_v2/encoder.cpp
    ${SRC}/arch/cohere_v2/longform.cpp
    ${SRC}/arch/cohere_v2/model.cpp
    ${SRC}/arch/cohere_v2/text.cpp
    ${SRC}/arch/cohere_v2/weights.cpp
)
target_include_directories(cohere-cli PRIVATE "${TRANSCRIBE_DIR}/include" "${SRC}")
target_compile_definitions(cohere-cli PRIVATE TRANSCRIBE_STATIC TRANSCRIBE_BUILD _USE_MATH_DEFINES)
target_link_libraries(cohere-cli PRIVATE ggml)
target_link_options(cohere-cli PRIVATE -Wl,--gc-sections)

add_executable(cohere-cli-tests tests/tests.cpp)
target_include_directories(cohere-cli-tests PRIVATE src)
