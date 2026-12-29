// WASM-target exports for libgme. The browser has no filesystem, so the load export takes the file's
// bytes from the Emscripten heap; the rest come from the shared bridge. The Kotlin/JS bindings call
// them via the Emscripten module's `_<name>` exports.

#include <chipbox_instance_web.h>

#include "Gme.h"

CHIPBOX_WEB_INSTANCE(gme, GmeInstance)

extern "C" {

// Loads a track from a byte buffer already copied into the WASM heap (the JS side does that with
// `_malloc` + `HEAPU8.set`). [track] is 0-based; pass 0 for single-track files. Returns 0 on success.
EMSCRIPTEN_KEEPALIVE
int chipbox_gme_load_data(ChipboxEmulator* instance, const uint8_t* data, int size, int track) {
    instance->guard([&] { static_cast<GmeInstance*>(instance)->loadData(data, size, track); });
    return instance->error() ? 1 : 0;
}

}  // extern "C"
