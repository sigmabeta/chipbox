// The Emscripten bridge over ChipboxEmulator, for the browser's `<X>WasmCore` classes.
//
// CHIPBOX_WEB_INSTANCE(gme, GmeInstance) exports, for the module's one thread:
//
//   int  chipbox_gme_create()                       a handle, or 0 when it can't be made
//   void chipbox_gme_destroy(handle)
//   int  chipbox_gme_play(handle, target, frames)   frames produced
//   int  chipbox_gme_sample_rate(handle)
//   const char *chipbox_gme_last_error(handle)      "" when there is none
//
// EMSCRIPTEN_KEEPALIVE exports them, so the CMake export list needs no entry. The load export is the
// core's own, because its arguments vary. A handle is the instance's address in the WASM heap;
// Kotlin makes no call without one.
//
// Loads and renders go through guard() as on the JVM. It only catches in a core built with
// -fexceptions: by default Emscripten leaves catch blocks out and a throw surfaces as a JavaScript
// error from the export, which the `Wasm<X>Emulator` catches and reports as its error.

#ifndef CHIPBOX_INSTANCE_WEB_H
#define CHIPBOX_INSTANCE_WEB_H

#include <emscripten.h>

#include "chipbox_emulator.h"

#define CHIPBOX_WEB_INSTANCE(core, InstanceClass)                                                     \
    extern "C" {                                                                                      \
    EMSCRIPTEN_KEEPALIVE ChipboxEmulator *chipbox_##core##_create() {                                 \
        return chipboxCreate<InstanceClass>();                                                        \
    }                                                                                                 \
    EMSCRIPTEN_KEEPALIVE void chipbox_##core##_destroy(ChipboxEmulator *instance) {                   \
        chipboxDestroy(instance);                                                                     \
    }                                                                                                 \
    EMSCRIPTEN_KEEPALIVE int chipbox_##core##_play(ChipboxEmulator *instance, int16_t *target, int frames) { \
        int produced = 0;                                                                             \
        instance->guard([&] { produced = instance->generateBuffer(target, frames); });                \
        return produced;                                                                              \
    }                                                                                                 \
    EMSCRIPTEN_KEEPALIVE int chipbox_##core##_sample_rate(ChipboxEmulator *instance) {                \
        return instance->sampleRate();                                                                \
    }                                                                                                 \
    EMSCRIPTEN_KEEPALIVE const char *chipbox_##core##_last_error(ChipboxEmulator *instance) {         \
        const char *error = instance->error();                                                        \
        return error ? error : "";                                                                    \
    }                                                                                                 \
    }

#endif //CHIPBOX_INSTANCE_WEB_H
