#ifndef CHIPBOX_TWOSF_H
#define CHIPBOX_TWOSF_H

#include <chipbox_emulator.h>

#include <cstdint>
#include <memory>

#include "Core/vio2sf/vio2sf.h"

// One emulated Nintendo DS, the song it plays and its latest error.
class CHIPBOX_HIDDEN TwosfInstance final : public ChipboxEmulator {
public:
    // Loads a file and its `_lib` chain. A failure is in lastError().
    void loadFile(const char *path);

    int32_t generateBuffer(int16_t *target, int32_t frames) override;
    const char *lastError() const override;
    int32_t sampleRate() const override;

private:
    struct Destroy {
        void operator()(xsf_state *xsf) const { xsf_destroy(xsf); }
    };

    std::unique_ptr<xsf_state, Destroy> xsf_; // Null unless the latest load succeeded.
    const char *last_error_ = nullptr;
};

#endif //CHIPBOX_TWOSF_H
