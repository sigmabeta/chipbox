# Shared native code for all Chipbox emulators: the vendored psflib/psf2fs
# (byte-identical across every PSF-derived emulator), the PSF file-I/O callback
# layer, the header-only `include/chipbox_env.h` debug-switch latch that every
# emulator core can use, and the instance contract (`chipbox_emulator.h`) with its
# JNI and WASM bridges (`chipbox_instance_jni.h`, `chipbox_instance_web.h`).
# Consumed via add_subdirectory + linking chipbox_native_common.

cmake_minimum_required(VERSION 3.22)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

if (EMSCRIPTEN)
    # WASM build — no JNI surface. The JNI bridge header includes <jni.h>, which
    # Emscripten's sysroot doesn't ship; the WASM entry points use plain `extern "C"` exports
    # in each emulator's `<Name>_Web.cpp` instead. `chipbox_psf_io.cpp`'s `fopen`/`fread` calls
    # resolve against Emscripten's MEMFS — the Kotlin layer writes the staged chain files into
    # MEMFS via `FS.writeFile` before each `loadTrackInternal`.
    add_library(chipbox_native_common STATIC
            psflib/psflib.c
            psflib/psf2fs.c
            chipbox_psf_io.cpp
    )
    target_include_directories(chipbox_native_common PUBLIC
            ${CMAKE_CURRENT_SOURCE_DIR}/psflib
            ${CMAKE_CURRENT_SOURCE_DIR}/include
    )
    # psflib/psf2fs include <zlib.h>. Emscripten only puts its zlib port's headers on the include
    # path for translation units compiled with `-sUSE_ZLIB=1`, and this static library's sources
    # are compiled separately from the executable that links the port — so the flag must be on the
    # library's compile options too (PUBLIC so consumers that include psflib.h see it as well).
    target_compile_options(chipbox_native_common PUBLIC "-sUSE_ZLIB=1")
else ()
    # Header-only instance contract and JNI bridge, for the emulators that need no psflib (the
    # PSF-based ones get it transitively via chipbox_native_common below).
    add_library(chipbox_instance INTERFACE)
    target_include_directories(chipbox_instance INTERFACE
            ${CMAKE_CURRENT_SOURCE_DIR}/include
    )

    add_library(chipbox_native_common STATIC
            psflib/psflib.c
            psflib/psf2fs.c
            chipbox_psf_io.cpp
    )

    # PUBLIC so consumers can #include <psflib.h>, <psf2fs.h>, <chipbox_psf_io.h> and
    # <chipbox_instance_jni.h> without knowing this module's layout.
    target_include_directories(chipbox_native_common PUBLIC
            ${CMAKE_CURRENT_SOURCE_DIR}/psflib
            ${CMAKE_CURRENT_SOURCE_DIR}/include
    )

    # psflib uses zlib; PUBLIC so the consuming .so links it too. The interface target is
    # propagated so PSF consumers get the instance headers as well.
    target_link_libraries(chipbox_native_common PUBLIC z chipbox_instance)
endif ()
