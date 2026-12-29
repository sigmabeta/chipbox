// WASM-target exports for the USF (Nintendo 64) emulator. The Emscripten.Makefile in this
// directory has long built lazyusf2 for the web (chip-player-js still uses it), and the
// CMakeLists.txt is already configured for the same cached-interpreter source list — only the
// JNI surface (`kotlin-jni.cpp`) is Android-specific.
//
// The cached-interpreter is roughly 10x slower than x86_64 dynarec, but Emscripten can't run
// x86 recompilers and the new_dynarec path needs JIT-eligible host memory. Audio rendering is
// still well under realtime for the USF library — chip-player-js demonstrates that at scale.
//
// psflib's chain-file loader (the `_lib.usf` siblings) `fopen`s into Emscripten's MEMFS — the
// Kotlin layer (`WasmUsfEmulator`) mirrors the staged track dir into MEMFS before calling
// `chipbox_usf_load_file`. The other exports come
// from the shared bridge.

#include <chipbox_instance_web.h>

#include "Usf.h"

CHIPBOX_WEB_INSTANCE(usf, UsfInstance)

extern "C" {

// Returns 0 on success.
EMSCRIPTEN_KEEPALIVE
int chipbox_usf_load_file(ChipboxEmulator* instance, const char* path) {
    instance->guard([&] { static_cast<UsfInstance*>(instance)->loadFile(path); });
    return instance->error() ? 1 : 0;
}

}  // extern "C"
