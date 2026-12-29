// WASM-target exports for the 2SF (NDS Sound Format) emulator. Uses vio2sf — Desmume-derived
// NDS core via the PSF-family loader chain. Same MEMFS bridging as PSF/SSF/USF/NCSF. The other
// exports come from the shared bridge.

#include <chipbox_instance_web.h>

#include "2sf.h"

CHIPBOX_WEB_INSTANCE(twosf, TwosfInstance)

extern "C" {

// Returns 0 on success.
EMSCRIPTEN_KEEPALIVE
int chipbox_twosf_load_file(ChipboxEmulator* instance, const char* path) {
    instance->guard([&] { static_cast<TwosfInstance*>(instance)->loadFile(path); });
    return instance->error() ? 1 : 0;
}

}  // extern "C"
