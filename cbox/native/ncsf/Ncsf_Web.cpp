// WASM-target exports for the NCSF (NDS Nitro Composer) emulator. PSF-family loader chain via
// psflib, same MEMFS bridging as PSF/SSF/USF — the Kotlin layer mirrors the staged track dir
// into Emscripten's MEMFS before calling chipbox_ncsf_load_file. The other exports come from the
// shared bridge.

#include <chipbox_instance_web.h>

#include "ncsf.h"

CHIPBOX_WEB_INSTANCE(ncsf, NcsfInstance)

extern "C" {

// Returns 0 on success.
EMSCRIPTEN_KEEPALIVE
int chipbox_ncsf_load_file(ChipboxEmulator* instance, const char* path) {
    instance->guard([&] { static_cast<NcsfInstance*>(instance)->loadFile(path); });
    return instance->error() ? 1 : 0;
}

}  // extern "C"
