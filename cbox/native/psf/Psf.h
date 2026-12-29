#ifndef CHIPBOX_PSF_H
#define CHIPBOX_PSF_H

#include <chipbox_emulator.h>

#include <cstdint>

// One PlayStation (PSF1) or PlayStation 2 (PSF2) and its latest error.
//
// slopsf runs the PS1/PS2 core purely via the HLE IOP-kernel path -- no copyrighted PS2/PS1 BIOS
// blob. PSF1 and PSF2 both boot through the HLE.
class CHIPBOX_HIDDEN PsfInstance final : public ChipboxEmulator {
public:
    PsfInstance() = default;
    ~PsfInstance() override;

    // Loads a PSF1 or PSF2 file and the `_lib` files beside it. A failure is in lastError().
    void loadFile(const char *path);

    int32_t generateBuffer(int16_t *target, int32_t frames) override;
    const char *lastError() const override;
    int32_t sampleRate() const override;

private:
    const char *open(const char *path);
    const char *openPsf1(const char *path);
    const char *openPsf2(const char *path);
    void release();

    // The machine: a block of psx_get_state_size() bytes. Null unless the latest load succeeded.
    void *emu_ = nullptr;
    // The PSF2 filesystem the machine reads its modules and data from while it runs.
    void *psf2fs_ = nullptr;
    bool is_ps2_ = false;
    // Always a string literal.
    const char *last_error_ = nullptr;
};

#endif //CHIPBOX_PSF_H
