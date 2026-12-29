#ifndef CHIPBOX_USF_H
#define CHIPBOX_USF_H

#include <chipbox_emulator.h>

#include <cstdint>
#include <string>

// One emulated Nintendo 64, the song it plays and its latest error.
class CHIPBOX_HIDDEN UsfInstance final : public ChipboxEmulator {
public:
    ~UsfInstance() override;

    // Loads a file and its `_lib` chain and renders far enough to learn its sample rate. A failure is
    // in lastError().
    void loadFile(const char *path);

    int32_t generateBuffer(int16_t *target, int32_t frames) override;
    const char *lastError() const override;
    int32_t sampleRate() const override;

private:
    void unload();

    // The song's rate, or the default when nothing is loaded.
    int32_t sample_rate_ = kDefaultSampleRate;
    void *state_ = nullptr; // Null unless the latest load succeeded.
    std::string error_;     // Empty when there is none. The core's own text is in state_, so it is copied.

    static constexpr int32_t kDefaultSampleRate = 44100;
};

#endif //CHIPBOX_USF_H
