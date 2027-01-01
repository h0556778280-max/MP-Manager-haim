# Common native root for every ABI (referenced unconditionally from
# app/build.gradle):
#   * mp_capstone_jni (Capstone 5.0.9 decoder bridge, BSD-3-Clause) is
#     always built via capstone-jni/ -- there is no prebuilt for it.
#   * mp_zstd and mp_aapt2_jni ship as prebuilt .so only (one per ABI, in
#     src/main/jniLibs/<abi>/); this project carries no buildable source
#     for either. AGP packages them automatically because they live under
#     jniLibs - nothing in this CMake root has to reference them. See
#     app/src/main/cpp/README.md for how to replace a prebuilt .so.
# Note: libmpio.so (mpio/mpio.c) is compiled for all 4 ABIs by the Gradle
# `buildMpioNative` task via tools/build-mpio.py into generated jniLibs, so it is
# intentionally excluded here to avoid duplicate packaging.
cmake_minimum_required(VERSION 3.22.1)
project(mp_native C)

# Capstone decoder bridge: always built (no prebuilt ships in jniLibs).
add_subdirectory(${CMAKE_CURRENT_SOURCE_DIR}/capstone-jni
        ${CMAKE_CURRENT_BINARY_DIR}/capstone-jni)
