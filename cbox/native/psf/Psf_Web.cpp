// WASM-target exports for the slopsf (PSF1/PSF2 HLE) emulator. Both PSF1 (PlayStation) and
// PSF2 (PlayStation 2) tracks boot through the HLE IOP-kernel path — no copyrighted BIOS
// blob required. psflib's chain-file loader reads `_lib*.psf` / `_lib*.psf2` siblings via
// `fopen`, which resolves against Emscripten MEMFS (`WasmPsfEmulator` pre-populates it).

#include <chipbox_instance_web.h>

#include "Psf.h"

CHIPBOX_WEB_INSTANCE(psf, PsfInstance)

extern "C" {

// Returns 0 on success.
EMSCRIPTEN_KEEPALIVE
int chipbox_psf_load_file(ChipboxEmulator* instance, const char* path) {
    instance->guard([&] { static_cast<PsfInstance*>(instance)->loadFile(path); });
    return instance->error() ? 1 : 0;
}

}  // extern "C"
