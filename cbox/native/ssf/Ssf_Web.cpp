// WASM-target exports for the SSF/DSF emulator. The Sega Saturn / Dreamcast PSF formats use
// psflib's loader chain, which calls back into `chipbox_psf_io.cpp`'s `fopen`/`fread` callbacks.
// On the browser those `fopen` calls hit Emscripten's MEMFS — the Kotlin side
// (`WasmSsfEmulator`) writes the staged main file and every chain-file `_lib*` sibling into
// MEMFS at the same paths before calling `chipbox_ssf_load_file`. The other exports come from the
// shared bridge.

#include <chipbox_instance_web.h>

#include "Ssf.h"

CHIPBOX_WEB_INSTANCE(ssf, SsfInstance)

extern "C" {

// Returns 0 on success.
EMSCRIPTEN_KEEPALIVE
int chipbox_ssf_load_file(ChipboxEmulator* instance, const char* path) {
    instance->guard([&] { static_cast<SsfInstance*>(instance)->loadFile(path); });
    return instance->error() ? 1 : 0;
}

}  // extern "C"
