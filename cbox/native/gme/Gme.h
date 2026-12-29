#ifndef CHIPBOX_GME_H
#define CHIPBOX_GME_H

#include <chipbox_emulator.h>

#include <cstdint>
#include <memory>

struct Music_Emu;

// One libgme emulator and its latest error.
class CHIPBOX_HIDDEN GmeInstance final : public ChipboxEmulator {
public:
    GmeInstance();
    ~GmeInstance() override;

    // Loads a file and starts its 0-based `track`. A failure is in lastError().
    void loadFile(const char *path, int32_t track);

    // The same for a file already in memory, which is only read during the call.
    void loadData(const uint8_t *data, int32_t size, int32_t track);

    int32_t generateBuffer(int16_t *target, int32_t frames) override;
    const char *lastError() const override;
    int32_t sampleRate() const override;

private:
    const char *openFile(const char *path, int32_t track);
    const char *openData(const uint8_t *data, int32_t size, int32_t track);
    void finishLoad(const char *error);

    // Null unless the latest load succeeded.
    std::unique_ptr<Music_Emu> emu_;
    // libgme's errors are string literals.
    const char *last_error_ = nullptr;
};

#endif //CHIPBOX_GME_H
