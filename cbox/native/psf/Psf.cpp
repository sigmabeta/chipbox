#include "Psf.h"

#include <cstdlib>
#include <cstring>
#include <strings.h>

#include <chipbox_psf_io.h>

#include "slop/psx.h"
#include "slop/iop.h"
#include "slop/r3000.h"

namespace {

// PSF1 spec: the initial PC/SP/region come from the FIRST PS-X EXE in load
// order (the deepest _lib, i.e. the sound driver), not the main psf. psflib
// delivers the deepest lib first, so `first` captures exactly that one.
struct Psf1LoadState {
    void *emu;
    bool first;
    unsigned refresh;
};

int psf1_info(void *context, const char *name, const char *value) {
    auto *state = static_cast<Psf1LoadState *>(context);

    if (!state->refresh && !strcasecmp(name, "_refresh")) {
        state->refresh = atoi(value);
    }

    return 0;
}

int psf1_load(void *context, const uint8_t *exe, size_t exe_size,
              const uint8_t *reserved, size_t reserved_size) {
    auto *state = static_cast<Psf1LoadState *>(context);

    if (reserved && reserved_size)
        return -1;

    if (exe_size < 0x800)
        return -1;

    uint32_t addr = get_le32(exe + 0x18);
    uint32_t size = (uint32_t) (exe_size - 0x800);

    addr &= 0x1fffff;
    if (addr < 0x10000 || size > 0x1f0000 || (addr + size) > 0x200000)
        return -1;

    void *iop = psx_get_iop_state(state->emu);
    iop_upload_to_ram(iop, addr, exe + 0x800, size);

    // Region marker lives in the PS-X EXE header; first match wins.
    if (!state->refresh) {
        if (!strncasecmp((const char *) exe + 113, "Japan", 5))
            state->refresh = 60;
        else if (!strncasecmp((const char *) exe + 113, "Europe", 6))
            state->refresh = 50;
        else if (!strncasecmp((const char *) exe + 113, "North America", 13))
            state->refresh = 60;
    }

    if (state->first) {
        void *r3000 = iop_get_r3000_state(iop);
        r3000_setreg(r3000, R3000_REG_PC, get_le32(exe + 0x10));
        r3000_setreg(r3000, R3000_REG_GEN + 29, get_le32(exe + 0x30)); // $sp
        // The PS-X EXE entry contract (per the reference eng_psf.c): the loader
        // sets $gp = gp0 (header 0x14) and $fp = $sp. With no BIOS the
        // HLE does it here; without $gp the driver's gp-relative globals
        // (sequencer/SPU buffers) read garbage -> runs but plays no notes.
        r3000_setreg(r3000, R3000_REG_GEN + 28, get_le32(exe + 0x14)); // $gp
        r3000_setreg(r3000, R3000_REG_GEN + 30, get_le32(exe + 0x30)); // $fp
        state->first = false;
    }

    return 0;
}

// Builds the tables that every machine reads and resolves the debug switches, once: psx_init()
// must not rewrite them while another machine runs. Call it under the load mutex.
bool initializeCore() {
    static const bool initialized = psx_init() == 0;
    return initialized;
}

}  // namespace

PsfInstance::~PsfInstance() {
    release();
}

void PsfInstance::loadFile(const char *path) {
    ChipboxLoadLock lock(chipboxLoadMutex());
    release();
    last_error_ = open(path);
    if (last_error_) {
        release();
    }
}

const char *PsfInstance::open(const char *path) {
    if (!initializeCore()) {
        return "Failed to initialize PSX core.";
    }

    int psf_version = psf_load(path, &psf_file_system, 0, 0, 0, 0, 0, 0, 0, 0);
    if (psf_version < 0) {
        return "Not a PSF file";
    }
    if (psf_version != 1 && psf_version != 2) {
        return "Not a PSF1 or PSF2 file";
    }

    emu_ = malloc(psx_get_state_size((uint8_t) psf_version));
    if (!emu_) {
        return "Failed to allocate PSX state.";
    }

    // Boots the HLE IOP kernel to a known entry point. Must run before any
    // EXE upload; will psx_hang() if psx_init() never succeeded.
    psx_clear_state(emu_, (uint8_t) psf_version);

    return psf_version == 1 ? openPsf1(path) : openPsf2(path);
}

const char *PsfInstance::openPsf1(const char *path) {
    Psf1LoadState state{emu_, true, 0};
    int ret = psf_load(path, &psf_file_system, 1, psf1_load, &state, psf1_info, &state, 1, 0, 0);
    if (ret < 0) {
        return "Invalid PSF1 file";
    }

    if (state.refresh) psx_set_refresh(emu_, state.refresh);
    return nullptr;
}

const char *PsfInstance::openPsf2(const char *path) {
    psf2fs_ = psf2fs_create();
    if (!psf2fs_) {
        return "Failed to allocate PS2 FS.";
    }

    Psf1LoadState state{emu_, true, 0};
    int ret = psf_load(
            path, &psf_file_system, 2, psf2fs_load_callback, psf2fs_, psf1_info, &state, 1, 0, 0);
    if (ret < 0) {
        return "Invalid PSF2 file";
    }

    if (state.refresh) psx_set_refresh(emu_, state.refresh);

    // The IOP runtime pulls its modules/data through this callback as it
    // executes; psf2fs_ holds the decompressed PSF2 filesystem.
    psx_set_readfile(emu_, (psx_readfile_t) psf2fs_virtual_readfile, psf2fs_);
    is_ps2_ = true;
    return nullptr;
}

int32_t PsfInstance::generateBuffer(int16_t *target, int32_t frames) {
    if (!emu_) {
        if (!last_error_) {
            last_error_ = "Cannot generate audio: emulator not loaded.";
        }
        return 0;
    }

    uint32_t samples = (uint32_t) frames;

    // Run until the requested number of stereo frames is produced. -1 is a
    // clean PS2 halt (track ended); only <= -2 is a real failure.
    sint32 r = psx_execute(emu_, 0x7fffffff, target, &samples, 0);
    if (r <= -2) {
        last_error_ = "PSX execution error.";
        return 0;
    }

    return (int32_t) samples;
}

void PsfInstance::release() {
    if (emu_) {
        psx_release_state(emu_);
        free(emu_);
        emu_ = nullptr;
    }
    if (psf2fs_) {
        psf2fs_delete(psf2fs_);
        psf2fs_ = nullptr;
    }
    is_ps2_ = false;
}

const char *PsfInstance::lastError() const {
    return last_error_;
}

int32_t PsfInstance::sampleRate() const {
    // HE clocks the IOP at 33868800 Hz for PS1 and 36864000 Hz for PS2, with a
    // fixed 768 cycles/sample (he/iop.c) -- i.e. 44100 Hz for PS1, 48000 Hz for
    // PS2. Reporting 44100 for PS2 makes it play pitched-down.
    return is_ps2_ ? 48000 : 44100;
}
