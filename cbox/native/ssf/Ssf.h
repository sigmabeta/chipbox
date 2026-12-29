#ifndef CHIPBOX_SSF_H
#define CHIPBOX_SSF_H

#include <chipbox_emulator.h>

#include <cstdint>
#include <cstdlib>
#include <memory>

// One emulated Saturn (SSF) or Dreamcast (DSF) sound system, the song it plays and its latest error.
class CHIPBOX_HIDDEN SsfInstance final : public ChipboxEmulator {
public:
    // Loads a file and its `_lib` chain. A failure is in lastError().
    void loadFile(const char *path);

    int32_t generateBuffer(int16_t *target, int32_t frames) override;
    const char *lastError() const override;
    int32_t sampleRate() const override;

private:
    struct Free {
        void operator()(void *memory) const { free(memory); }
    };

    // The new error, or null.
    const char *open(const char *path);

    std::unique_ptr<void, Free> state_; // Null unless the latest load succeeded.
    const char *last_error_ = nullptr;
};

#endif //CHIPBOX_SSF_H
