cmake_minimum_required(VERSION 3.22.1)
project(fxdsp_feasibility LANGUAGES CXX)

# Match upstream FXDSP C++20 configuration.
set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS ON) # Required for POSIX M_PI / M_LN2 & complex literal -1.0if

option(FXDSP_ENABLE_AUTO_FETCH "Automatically run fetch_fxdsp.py if pinned sources are missing" ON)
option(FXDSP_BUILD_HOST_TESTS "Build the host-side test runner executable" ON)

set(FXDSP_HARNESS_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/..")
set(FXDSP_VENDOR_DIR "${FXDSP_HARNESS_ROOT}/third_party/fxdsp")
set(FXDSP_FETCH_SCRIPT "${FXDSP_HARNESS_ROOT}/scripts/fetch_fxdsp.py")

set(FXDSP_REQUIRED_FILES
    "${FXDSP_VENDOR_DIR}/LICENSE"
    "${FXDSP_VENDOR_DIR}/filters/biquad.h"
    "${FXDSP_VENDOR_DIR}/filters/biquad.cpp"
    "${FXDSP_VENDOR_DIR}/util/amplitude.h"
    "${FXDSP_VENDOR_DIR}/util/amplitude.cpp"
    "${FXDSP_VENDOR_DIR}/util/math_ext.h"
    "${FXDSP_VENDOR_DIR}/log.h"
)

set(FXDSP_MISSING_FILE FALSE)
foreach(req_file IN LISTS FXDSP_REQUIRED_FILES)
    if(NOT EXISTS "${req_file}")
        set(FXDSP_MISSING_FILE TRUE)
    endif()
endforeach()

if(FXDSP_MISSING_FILE AND FXDSP_ENABLE_AUTO_FETCH)
    find_package(Python3 REQUIRED COMPONENTS Interpreter)
    message(STATUS "Fetching pinned FXDSP subset via ${FXDSP_FETCH_SCRIPT}")
    execute_process(
        COMMAND "${Python3_EXECUTABLE}" "${FXDSP_FETCH_SCRIPT}" --project-dir "${FXDSP_HARNESS_ROOT}"
        RESULT_VARIABLE FETCH_RC
    )
    if(NOT FETCH_RC EQUAL 0)
        message(FATAL_ERROR "Failed to fetch/verify pinned FXDSP sources (exit code ${FETCH_RC}).")
    endif()
endif()

foreach(req_file IN LISTS FXDSP_REQUIRED_FILES)
    if(NOT EXISTS "${req_file}")
        message(FATAL_ERROR "Required pinned FXDSP file missing: ${req_file}. Run scripts/fetch_fxdsp.py first.")
    endif()
endforeach()

set(FXDSP_BIQUAD_CPP "${FXDSP_VENDOR_DIR}/filters/biquad.cpp")
if(NOT ANDROID AND CMAKE_CXX_COMPILER_ID STREQUAL "GNU")
    # Upstream filters/biquad.cpp:145 compiles `exp(w * -1.0if)` where unqualified
    # pow()/log2() deduce `w` as double under GCC/libstdc++, causing a compile error
    # in std::operator*(double, std::complex<float>). Keep third_party/fxdsp untouched
    # and apply the single-line cast to a build-directory copy for host GCC testing.
    file(READ "${FXDSP_BIQUAD_CPP}" _biquad_src)
    string(REPLACE
        "#include \"biquad.h\""
        "#include \"filters/biquad.h\""
        _biquad_patched
        "${_biquad_src}"
    )
    string(REPLACE
        "#include \"../"
        "#include \""
        _biquad_patched
        "${_biquad_patched}"
    )
    string(REPLACE
        "auto ze = exp(w * -1.0if);"
        "auto ze = exp(static_cast<float>(w) * -1.0if);"
        _biquad_patched
        "${_biquad_patched}"
    )
    set(FXDSP_BIQUAD_CPP "${CMAKE_CURRENT_BINARY_DIR}/biquad_libstdcpp_compat.cpp")
    file(WRITE "${FXDSP_BIQUAD_CPP}" "${_biquad_patched}")
    message(STATUS "Applied documented libstdc++ compat cast (patches/0001-biquad-libstdcpp-gen-graph.patch) to build copy of biquad.cpp")
endif()

# Static library containing ONLY the low-level FXDSP BiquadFilter subset.
# Explicitly excludes: Boost, KissFFT, Oboe, BoringSSL, OpenSLES, FIR, convolver,
# graphic EQ, effects, sinks, wave/pcm, log.cpp, and upstream jni.cpp.
add_library(fxdsp_biquad STATIC
    "${FXDSP_BIQUAD_CPP}"
    "${FXDSP_VENDOR_DIR}/util/amplitude.cpp"
)
target_include_directories(fxdsp_biquad PUBLIC "${FXDSP_VENDOR_DIR}")
target_compile_options(fxdsp_biquad PRIVATE -Wall -Wextra -fexceptions -fno-rtti)

# Shared deterministic test harness engine (used by both host CLI and Android JNI).
add_library(fxdsp_harness_core STATIC
    "${CMAKE_CURRENT_SOURCE_DIR}/src/fxdsp_harness.cpp"
)
target_include_directories(fxdsp_harness_core
    PUBLIC
        "${CMAKE_CURRENT_SOURCE_DIR}/include"
        "${FXDSP_VENDOR_DIR}"
)
target_link_libraries(fxdsp_harness_core PUBLIC fxdsp_biquad)
target_compile_options(fxdsp_harness_core PRIVATE -Wall -Wextra -Wpedantic)

# Stage 2: Isolated AURALIS-owned biquad EQ prototype (no FXDSP compile-time dep).
add_library(auralis_eq_proto STATIC
    "${CMAKE_CURRENT_SOURCE_DIR}/auralis_eq/src/auralis_eq_coefficients.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/auralis_eq/src/auralis_eq_engine.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/auralis_eq/src/auralis_eq_suite.cpp"
)
target_include_directories(auralis_eq_proto
    PUBLIC
        "${CMAKE_CURRENT_SOURCE_DIR}/auralis_eq/include"
)
target_compile_options(auralis_eq_proto PRIVATE -Wall -Wextra -Wpedantic -fno-rtti)

# Stage 3A: Real-time music playback adapter (PCM conversion, SPSC ring buffer,
# true bypass, and atomic diagnostics wrapping unmodified AuralisEqEngine).
add_library(stage3a_playback_core STATIC
    "${CMAKE_CURRENT_SOURCE_DIR}/src/stage3a_playback_core.cpp"
)
target_include_directories(stage3a_playback_core
    PUBLIC
        "${CMAKE_CURRENT_SOURCE_DIR}/include"
)
target_link_libraries(stage3a_playback_core PUBLIC auralis_eq_proto)
target_compile_options(stage3a_playback_core PRIVATE -Wall -Wextra -Wpedantic -fno-rtti)

if(ANDROID)
    # Standalone Android native library (no Oboe, no BoringSSL, no OpenSLES).
    add_library(fxdsp_feasibility SHARED
        "${CMAKE_CURRENT_SOURCE_DIR}/src/jni_bridge.cpp"
        "${CMAKE_CURRENT_SOURCE_DIR}/src/alloc_tracker.cpp"
    )
    target_link_libraries(fxdsp_feasibility PRIVATE fxdsp_harness_core stage3a_playback_core auralis_eq_proto)
    target_compile_options(fxdsp_feasibility PRIVATE -Wall -Wextra)
    # Ensure 16 KiB ELF segment alignment for Android 15+ devices.
    target_link_options(fxdsp_feasibility PRIVATE "-Wl,-z,max-page-size=16384")
    # Note: log library is NOT required because biquad.cpp only invokes ALOGV,
    # which compiles to a no-op when LOG_VERBOSE is undefined.
elseif(FXDSP_BUILD_HOST_TESTS)
    find_package(Threads REQUIRED)

    add_executable(fxdsp_host_tests
        "${CMAKE_CURRENT_SOURCE_DIR}/src/host_main.cpp"
        "${CMAKE_CURRENT_SOURCE_DIR}/src/alloc_tracker.cpp"
    )
    target_link_libraries(fxdsp_host_tests PRIVATE fxdsp_harness_core)
    target_compile_options(fxdsp_host_tests PRIVATE -Wall -Wextra)

    add_executable(stage2_eq_tests
        "${CMAKE_CURRENT_SOURCE_DIR}/auralis_eq/tests/stage2_tests.cpp"
        "${CMAKE_CURRENT_SOURCE_DIR}/src/alloc_tracker.cpp"
    )
    target_include_directories(stage2_eq_tests PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/include")
    target_link_libraries(stage2_eq_tests PRIVATE auralis_eq_proto Threads::Threads)
    target_compile_options(stage2_eq_tests PRIVATE -Wall -Wextra -Wpedantic)

    add_executable(stage3a_tests
        "${CMAKE_CURRENT_SOURCE_DIR}/tests/stage3a_tests.cpp"
        "${CMAKE_CURRENT_SOURCE_DIR}/src/alloc_tracker.cpp"
    )
    target_include_directories(stage3a_tests PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/include")
    target_link_libraries(stage3a_tests PRIVATE stage3a_playback_core Threads::Threads)
    target_compile_options(stage3a_tests PRIVATE -Wall -Wextra -Wpedantic)

    enable_testing()
    add_test(
        NAME fxdsp_biquad_feasibility_suite
        COMMAND fxdsp_host_tests --strict
    )
    add_test(
        NAME auralis_stage2_eq_suite
        COMMAND stage2_eq_tests --iterations 150
    )
    add_test(
        NAME auralis_stage3a_playback_suite
        COMMAND stage3a_tests
    )
endif()
