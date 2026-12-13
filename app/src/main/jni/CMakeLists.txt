cmake_minimum_required(VERSION 3.22.1)

project("peerlinkprime")

set(CMAKE_CXX_STANDARD 17)

# ══════════════════════════════════════════════════════════════════
# SHIZUKU CMakeLists.txt links against:
#   target_link_libraries(libshizuku.so log cxx::cxx)
#
# cxx::cxx is org.lsposed.libcxx:libcxx — a prebuilt libc++ static lib.
# Shizuku uses it to get a consistent C++ runtime across ROM variants.
# It also happens to provide the <android/api-level.h> inline functions
# through the NDK headers it packages.
#
# YOUR OLD CMakeLists.txt had:
#   target_link_libraries(libpeerlinkstarter.so log)
#
# starter.cpp calls android_get_device_api_level() — a function declared
# as a static inline in <android/api-level.h> (NDK system header).
# Without that header included AND without the android system library linked,
# the function call resolves to an undefined symbol at link time.
#
# THE FIX: link the NDK "android" library. It provides android_get_device_api_level()
# and is the standard NDK way to use Android system APIs from native code.
# This is lighter than pulling in cxx::cxx (no additional AAR dependency needed).
# ══════════════════════════════════════════════════════════════════

add_compile_options(-Werror=format -fdata-sections -ffunction-sections -fno-exceptions -fno-rtti -fno-threadsafe-statics)

if (NOT CMAKE_BUILD_TYPE STREQUAL "Debug")
    message("Builing Release...")

    add_compile_options(-Os -flto -fvisibility=hidden -fvisibility-inlines-hidden)
    add_link_options(-flto -Wl,--exclude-libs,ALL -Wl,--gc-sections -Wl,--strip-all)
else ()
    message("Builing Debug...")

    add_definitions(-DDEBUG)
endif ()

add_library(peerlinkbackend SHARED
        peerlink_backend.cpp
        ferry_send.cpp
        engine_host.cpp
        bot_workers.cpp
        bot_batch.cpp
        bot_media.cpp
        game/squad_input.c
        game/database_input.c
        game/online_inputs.c
        game/match_context.c
        game/room_rules.c
        game/participants.c
        game/preview_proceed.c
        game/preview_host.cpp
        game/halftime_handoff_lab.cpp
        game/executable_patch.cpp
        game/network_startup_diagnostics.cpp
        game/match_lifecycle_diagnostics.cpp
        game/match_stop_diagnostics.cpp
        game/match_state_diagnostics.cpp
        game/restart_diagnostics.cpp
        game/match_frame_hooks.cpp
        game/game_work_timing.cpp
        game/diagnostic_journal.cpp
        game/network_socket_diagnostics.cpp
        game/null_ui_guard.cpp)

target_link_libraries(peerlinkbackend c++_shared log android dl)

if (PEERLINK_ENGINE_LAB)
    target_compile_definitions(peerlinkbackend PRIVATE "$<$<CONFIG:Debug>:PEERLINK_ENGINE_LAB=1>")
    if (PEERLINK_NATURAL_HALFTIME_TEST)
        target_compile_definitions(peerlinkbackend PRIVATE "$<$<CONFIG:Debug>:PEERLINK_NATURAL_HALFTIME_TEST=1>")
    endif()
endif()

# The diagnostic APK needs run-as and symbols. Optimize PeerLink's native
# match host and observers as well as its packet transport in this build.
target_compile_options(peerlinkbackend PRIVATE "$<$<CONFIG:Debug>:-O2>")

add_executable(libpeerlinkstarter.so
        starter.cpp
        misc.cpp
        selinux.cpp
        cgroup.cpp)

# The paired ADB shell starts this executable outside the app's native library namespace.
target_link_options(libpeerlinkstarter.so PRIVATE -static-libstdc++ "LINKER:--as-needed")
target_link_libraries(libpeerlinkstarter.so log android)

if (NOT CMAKE_BUILD_TYPE STREQUAL "Debug")
    add_custom_command(TARGET libpeerlinkstarter.so POST_BUILD
            COMMAND ${CMAKE_STRIP} --remove-section=.comment "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}/libpeerlinkstarter.so")
endif ()

# ---------------------------------------------------------------------------
# engine_probe -- first stone of the engine bridge.
#
# Built as an executable that happens to be named .so, exactly like the
# starter above, so it ships in the same nativeLibraryDir and is reachable by
# the shell-uid helper with no extra plumbing.
#
# It locates the installed game's libUE4.so, reports its size and SHA-256
# (so we always anchor to the build actually on the phone), stages a copy the
# bot owns, and then attempts to load it inside a forked child so that a
# crash during the engine's ~11,900 registration functions is reported as a
# signal rather than killing the probe.
#
# Needs "dl" for dlopen/dlsym/dlerror.
# ---------------------------------------------------------------------------
add_executable(libpeerlinkengine.so
        engine_probe.cpp)

target_link_libraries(libpeerlinkengine.so c++_shared log dl)

if (NOT CMAKE_BUILD_TYPE STREQUAL "Debug")
    add_custom_command(TARGET libpeerlinkengine.so POST_BUILD
            COMMAND ${CMAKE_STRIP} --remove-section=.comment "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}/libpeerlinkengine.so")
endif ()
