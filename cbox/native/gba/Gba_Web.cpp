// WASM-target exports for the GSF (GBA Sound Format) emulator. Backed by mgba — the same
// full GBA core that runs the standalone player. psflib's chain-file loader resolves through
// Emscripten MEMFS once `WasmGbaEmulator` mirrors the staged track dir into it. The exports
// other than load come from the shared bridge.

#include <chipbox_instance_web.h>

#include "Gba.h"

CHIPBOX_WEB_INSTANCE(gba, GbaInstance)

extern "C" {

// Returns 0 on success.
EMSCRIPTEN_KEEPALIVE
int chipbox_gba_load_file(ChipboxEmulator* instance, const char* path) {
    instance->guard([&] { static_cast<GbaInstance*>(instance)->loadFile(path); });
    return instance->error() ? 1 : 0;
}

}  // extern "C"
