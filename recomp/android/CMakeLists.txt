# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright (c) 2026 DFD (dfdx047)
# Additional terms under GPLv3 Section 7(b) apply to DFD (dfdx047) contributions; see NOTICE.

# libun5.so: Naruto Shippuden: Ultimate Ninja 5 recompiled, for Android arm64. Configured by recomp/android/build.sh with
# the NDK's toolchain file. The runtime has no window here: it sends its GS stream through a ring in memory to
# libbt4gsx.so (PCSX2's GS with Vulkan, ARMSX2's Android build, the integration of Dragon Rage's port/bt4).
#
#   PS2R     build/PS2Recomp with recomp/patches, and the generated code in ps2xRuntime/src/runner
#   SDL3     SDL3 for Android (include/, lib/libSDL3.so): the same as the launcher's org.libsdl.app classes
#   FFMPEG   FFmpeg for Android (include/, lib/*.a): the movies
cmake_minimum_required(VERSION 3.21)
project(un5 C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(RT "${PS2R}/ps2xRuntime")
set(HOST "${CMAKE_CURRENT_SOURCE_DIR}/host")

# The test devices are at least ARMv8.2-A (Cortex-A55/A76/A77). UN5_MARCH=armv8-a (build.sh with HL_V80=1) makes the
# libun5_v80.so the launcher picks on ARMv8.0 CPUs (the Mi A3's Snapdragon 665). No FMA contraction: ARM fuses by
# default, and the PS2 does not.
set(UN5_MARCH "armv8.2-a" CACHE STRING "the -march of the engine")
set(UN5_ARCH -march=${UN5_MARCH})
set(UN5_NUMERIC -fno-strict-aliasing -fwrapv -ffp-contract=off)
add_compile_options(${UN5_ARCH} ${UN5_NUMERIC})
add_compile_definitions(PS2X_HEADLESS_HOST=1 USE_SSE2NEON)
# HL_WATCH_BUILD=ON (lab only, HL_WATCH_BUILD=1 build.sh, in build/android_watch): the write watch of host/hl_watch.cpp
option(HL_WATCH_BUILD "lab build: HL_WATCH=<address> logs the guest writes there" OFF)
if(HL_WATCH_BUILD)
    add_compile_definitions(HL_WATCH_BUILD=1)
endif()

include(FetchContent)
set(FETCHCONTENT_QUIET TRUE)
# SSE intrinsics of the runtime and of the generated code, on NEON
FetchContent_Declare(sse2neon GIT_REPOSITORY https://github.com/DLTcollab/sse2neon.git GIT_TAG v1.9.1 GIT_SHALLOW TRUE)
FetchContent_MakeAvailable(sse2neon)
include_directories(${sse2neon_SOURCE_DIR})
# only raylib's header: its few functions the runtime uses are answered by host/raylib_host.cpp
FetchContent_Declare(raylib GIT_REPOSITORY https://github.com/raysan5/raylib.git GIT_TAG 5.5 GIT_SHALLOW TRUE)
FetchContent_GetProperties(raylib)
if(NOT raylib_POPULATED)
    FetchContent_Populate(raylib)
endif()
include_directories("${raylib_SOURCE_DIR}/src")

add_library(ffmpeg INTERFACE)
target_include_directories(ffmpeg INTERFACE "${FFMPEG}/include")
target_link_libraries(ffmpeg INTERFACE "${FFMPEG}/lib/libavformat.a" "${FFMPEG}/lib/libavcodec.a" "${FFMPEG}/lib/libswresample.a"
    "${FFMPEG}/lib/libswscale.a" "${FFMPEG}/lib/libavutil.a")

add_subdirectory("${PS2R}/ps2xIOP" ps2xIOP EXCLUDE_FROM_ALL)
# (its read32 and the like are called once per IOP instruction, across files)
target_compile_options(ps2_iop PRIVATE -flto=thin)

# The SPU2 of ARMSX2 (see spu2/hl_spu2.cpp), its sources as they are in Dragon Rage's tree
set(SPU2_SRC "${ARMSX2}/pcsx2/SPU2")
add_library(hl_spu2 STATIC spu2/hl_spu2.cpp ${SPU2_SRC}/ADSR.cpp ${SPU2_SRC}/Debug.cpp ${SPU2_SRC}/Dma.cpp ${SPU2_SRC}/Mixer.cpp
    ${SPU2_SRC}/ReadInput.cpp ${SPU2_SRC}/RegTable.cpp ${SPU2_SRC}/Reverb.cpp ${SPU2_SRC}/ReverbResample.cpp ${SPU2_SRC}/spu2_neon.cpp
    ${SPU2_SRC}/spu2sys.cpp)
target_include_directories(hl_spu2 PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/spu2/compat" "${ARMSX2}/pcsx2" "${ARMSX2}"
    "${ARMSX2}/3rdparty/fmt/include" "${PS2R}/ps2xIOP/src" "${SDL3}/include")
target_compile_definitions(hl_spu2 PRIVATE PCSX2_CORE)
target_compile_options(hl_spu2 PRIVATE -O3)

set(L "${RT}/src/lib")
file(GLOB_RECURSE KERNEL_SRC CONFIGURE_DEPENDS "${L}/Kernel/*.cpp")
add_library(ps2_runtime STATIC
    ${L}/game_overrides.cpp ${L}/gs/ps2_gif_arbiter.cpp ${L}/ps2_audio.cpp ${L}/ps2_audio_vag.cpp ${L}/gs/ps2_gs_memory.cpp
    ${L}/gs/gs_frontend.cpp ${L}/gs/gs_cpu_backend.cpp ${L}/gs/hl_gs_live.cpp ${L}/ps2_iop_host.cpp ${L}/ps2_memory.cpp ${L}/ps2_pad.cpp
    ${L}/ps2_rom_device.cpp ${L}/ps2_vfs.cpp ${L}/hl_perf.cpp ${L}/hl_vif_dump.cpp ${L}/hl_vu_worker.cpp ${L}/ps2_runtime.cpp ${L}/ps2_vif1_interpreter.cpp ${L}/vu/ps2_vu1_core.cpp ${L}/vu/ps2_vu_fast.cpp
    ${L}/vu/ps2_vu1_upper.cpp ${L}/vu/ps2_vu1_lower.cpp ${L}/games_database.cpp ${KERNEL_SRC})
target_include_directories(ps2_runtime PUBLIC "${RT}/include" "${L}/Kernel" "${L}/gs" "${HOST}")
target_compile_definitions(ps2_runtime PUBLIC PS2X_IOP_RPC_TRACE=0 PS2X_ENABLE_IOP_RPC_TRACE=0)
target_compile_definitions(ps2_runtime PRIVATE PS2X_HAS_FFMPEG=1)
target_compile_options(ps2_runtime PRIVATE -O3)
# The threaded VU: without these LLVM folds every "goto *op->label" into one indirect branch, and the predictor has
# one entry for the whole program
set_source_files_properties(${L}/vu/ps2_vu_fast.cpp PROPERTIES COMPILE_FLAGS "-mllvm -tail-dup-pred-size=4096 -mllvm -tail-dup-succ-size=4096")
target_link_libraries(ps2_runtime PUBLIC ffmpeg ps2_iop)

# NOMINUM_VU1=1 (host/hl_nominum_vu1.cpp): Nominum Render's VIF1 and VU1, from an export of its repository (git archive of the
# commit, recomp/android/build.sh does it) and the recompiled VU1 blocks nominum-vurec made from the VIF dumps (game code: build/)
set(HL_NOMINUM_DIR "" CACHE PATH "Nominum Render's source (an export of one commit)")
if(NOT HL_NOMINUM_DIR OR NOT EXISTS "${HL_NOMINUM_DIR}/core/vif1.cpp")
    message(FATAL_ERROR "HL_NOMINUM_DIR: no Nominum Render source at '${HL_NOMINUM_DIR}'")
endif()
add_library(nominum_vu1 STATIC "${HL_NOMINUM_DIR}/core/vif1.cpp" "${HL_NOMINUM_DIR}/core/vu1/vu1_core.cpp"
    "${HL_NOMINUM_DIR}/core/vu1/vu1_upper.cpp" "${HL_NOMINUM_DIR}/core/vu1/vu1_lower.cpp" "${HL_NOMINUM_DIR}/core/vu1/vu_fast.cpp")
file(GLOB HL_NOMINUM_REC "${HL_NOMINUM_DIR}/build/vu1rec/*.cpp")
if(HL_NOMINUM_REC)
    target_sources(nominum_vu1 PRIVATE ${HL_NOMINUM_REC})
    list(LENGTH HL_NOMINUM_REC _n)
    message(STATUS "Nominum VU1: ${_n} files of recompiled blocks")
else()
    target_sources(nominum_vu1 PRIVATE "${HL_NOMINUM_DIR}/core/vu1/rec_none.cpp")
    message(STATUS "Nominum VU1: no recompiled blocks (no ${HL_NOMINUM_DIR}/build/vu1rec)")
endif()
# (PRIVATE, and on host/hl_nominum_vu1.cpp alone below: the folder's name carries the commit, and as PUBLIC every file of un5
# got it on its command line, so each new commit of Nominum rebuilt all 739 units of the game's code, 2026-11-13)
target_include_directories(nominum_vu1 PRIVATE "${HL_NOMINUM_DIR}")
# -O3: the recompiled VU1 blocks 3% faster than at -O2 on the Mi A3 (the replay, 2026-11-12)
target_compile_options(nominum_vu1 PRIVATE -O3 -Wno-unused-parameter -Wno-unused-variable -Wno-unused-label
    -Wno-unused-but-set-variable -Wno-deprecated-enum-enum-conversion)
set_source_files_properties("${HL_NOMINUM_DIR}/core/vu1/vu_fast.cpp" PROPERTIES COMPILE_FLAGS "-mllvm -tail-dup-pred-size=4096 -mllvm -tail-dup-succ-size=4096")

# The generated game code: one translation unit per 32 functions, or the build takes hours.
file(GLOB RUNNER_SRC CONFIGURE_DEPENDS "${RT}/src/runner/*.cpp")
list(REMOVE_ITEM RUNNER_SRC "${RT}/src/runner/main.cpp")
# The online match (host/online: the line, the lockstep and the glue, hl_online.cpp; tested on the PC by host/online/tests/run.sh)
set(HL_ONLINE_SRC "${HOST}/online/hl_online.cpp" "${HOST}/online/match_session.cpp" "${HOST}/online/link.cpp" "${HOST}/online/stun.cpp"
    "${HOST}/online/session.cpp" "${HOST}/online/lockstep.cpp")
add_library(un5 SHARED ${RUNNER_SRC} "${RT}/src/main.cpp" "${HOST}/un5_main.cpp" "${HOST}/raylib_host.cpp" "${HOST}/hl_game.cpp"
    "${HOST}/hl_nominum_vu1.cpp" "${HOST}/hl_watch.cpp" ${HL_ONLINE_SRC})
set_target_properties(un5 PROPERTIES UNITY_BUILD ON UNITY_BUILD_BATCH_SIZE 32)
# HL_PACK_ID=<mod>: a mod's code pack (recomp/android/build.sh --mod <mod>), libun5_<mod>.so, which runs the mod's program
if(HL_PACK_ID)
    set_source_files_properties("${HOST}/un5_main.cpp" PROPERTIES COMPILE_DEFINITIONS "HL_PACK_ID=\"${HL_PACK_ID}\"")
endif()
set_source_files_properties("${RT}/src/main.cpp" "${HOST}/un5_main.cpp" "${HOST}/raylib_host.cpp" "${HOST}/hl_game.cpp" "${HOST}/hl_nominum_vu1.cpp" "${HOST}/hl_watch.cpp"
    ${HL_ONLINE_SRC} PROPERTIES SKIP_UNITY_BUILD_INCLUSION ON)
set_source_files_properties("${RT}/src/main.cpp" PROPERTIES COMPILE_DEFINITIONS "main=ps2x_runtime_main")
# the function tables are long and plain: optimizing them only costs time
file(GLOB UN5_TABLES CONFIGURE_DEPENDS "${RT}/src/runner/register_functions.cpp" "${RT}/src/runner/*overlays*.cpp" "${RT}/src/runner/*_register.cpp")
set_source_files_properties(${UN5_TABLES} PROPERTIES COMPILE_OPTIONS "-O0" SKIP_UNITY_BUILD_INCLUSION ON)
set(UN5_RUNNER_OPT "-O2" CACHE STRING "Optimisation of the generated game code")
target_compile_options(un5 PRIVATE ${UN5_RUNNER_OPT})
target_include_directories(un5 PRIVATE "${RT}/include" "${L}" "${L}/Kernel" "${SDL3}/include")
target_link_libraries(un5 PRIVATE ps2_runtime hl_spu2 nominum_vu1 "${SDL3}/lib/libSDL3.so" android log z m dl)
set_property(SOURCE "${HOST}/hl_nominum_vu1.cpp" APPEND PROPERTY INCLUDE_DIRECTORIES "${HL_NOMINUM_DIR}")
target_link_options(un5 PRIVATE -Wl,--gc-sections -Wl,-z,max-page-size=16384 -Wl,-Bsymbolic-functions -flto=thin -static-libstdc++)
