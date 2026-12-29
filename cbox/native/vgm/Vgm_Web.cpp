// WASM-target exports for libvgm. The browser has no filesystem, so the load export takes the file's
// bytes from the Emscripten heap; the rest come from the shared bridge. The Kotlin/JS bindings call
// them via the Emscripten module's `_<name>` exports.

#include <chipbox_instance_web.h>

#include "Vgm.h"

CHIPBOX_WEB_INSTANCE(vgm, VgmInstance)

extern "C" {

// Loads a track from a byte buffer already copied into the WASM heap; the instance keeps its own copy.
// Returns 0 on success.
EMSCRIPTEN_KEEPALIVE
int chipbox_vgm_load_data(ChipboxEmulator* instance, const uint8_t* data, int size) {
    instance->guard([&] { static_cast<VgmInstance*>(instance)->loadData(data, size); });
    return instance->error() ? 1 : 0;
}

}  // extern "C"
