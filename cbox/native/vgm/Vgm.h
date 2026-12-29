#ifndef CHIPBOX_VGM_H
#define CHIPBOX_VGM_H

#include <chipbox_emulator.h>

#include <cstdint>
#include <memory>
#include <vector>

#include "player/playera.hpp"
#include "utils/DataLoader.h"

// One libvgm player with its loaded file, and the latest error.
class CHIPBOX_HIDDEN VgmInstance final : public ChipboxEmulator {
public:
    // Loads a file and starts it. A failure is in lastError().
    void loadFile(const char *path);

    // The same for a file already in memory, which is only read during the call.
    void loadData(const uint8_t *data, int32_t size);

    int32_t generateBuffer(int16_t *target, int32_t frames) override;
    const char *lastError() const override;
    int32_t sampleRate() const override;

private:
    struct LoaderDeleter {
        void operator()(DATA_LOADER *loader) const { DataLoader_Deinit(loader); }
    };

    void unload();
    void finishLoad(const char *error);
    const char *start();

    // In order of dependence, so that the player goes first: it reads from the loader, and a memory
    // loader reads from the copied file.
    std::vector<uint8_t> file_;
    std::unique_ptr<DATA_LOADER, LoaderDeleter> loader_;
    // Null unless the latest load succeeded.
    std::unique_ptr<PlayerA> player_;
    // Always a string literal.
    const char *last_error_ = nullptr;
};

#endif //CHIPBOX_VGM_H
