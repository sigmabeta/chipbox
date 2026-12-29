#ifndef CHIPBOX_NCSF_H
#define CHIPBOX_NCSF_H

#include <chipbox_emulator.h>

#include <cstdint>
#include <memory>
#include <string>
#include <vector>

struct Player;
struct SDAT;

// One SSEQ Player, the song it plays and its latest error.
class CHIPBOX_HIDDEN NcsfInstance final : public ChipboxEmulator {
public:
    NcsfInstance();
    ~NcsfInstance() override;

    // Loads a file and its `_lib` chain and starts the sequence it names. A failure is in lastError().
    void loadFile(const char *path);

    int32_t generateBuffer(int16_t *target, int32_t frames) override;
    const char *lastError() const override;
    int32_t sampleRate() const override;

private:
    void unload();

    // The player reads the SDAT, so it is declared last and goes first.
    std::vector<uint8_t> rom_;
    std::unique_ptr<SDAT> sdat_;
    std::unique_ptr<Player> player_; // Null unless the latest load succeeded.
    std::vector<uint8_t> sample_buffer_;
    std::string error_; // Empty when there is none.
};

#endif //CHIPBOX_NCSF_H
