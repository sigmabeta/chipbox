#ifndef CHIPBOX_GBA_H
#define CHIPBOX_GBA_H

#include <chipbox_emulator.h>

#include <cstddef>
#include <cstdint>
#include <cstdlib>
#include <vector>

#include "GbaOutput.h"

struct mCore;

// The ROM psflib assembles from a GSF and its libraries.
struct gsf_loader_state
{
    int entry_set;
    uint32_t entry;
    uint8_t * data;
    size_t data_size;
    gsf_loader_state() : entry_set( 0 ), entry( 0 ), data( 0 ), data_size( 0 ) { }
    gsf_loader_state(const gsf_loader_state &) = delete;
    gsf_loader_state &operator=(const gsf_loader_state &) = delete;
    ~gsf_loader_state() { clear(); }
    // psflib's callback allocates with malloc/realloc, so it must be freed, not deleted.
    void clear() { free( data ); data = 0; data_size = 0; entry_set = 0; }
};

// One mGBA core playing one GSF, and its latest error.
class CHIPBOX_HIDDEN GbaInstance final : public ChipboxEmulator {
public:
    ~GbaInstance() override;

    // Loads a GSF and its libraries from the files beside it. A failure is in lastError().
    void loadFile(const char *path);

    int32_t generateBuffer(int16_t *target, int32_t frames) override;
    const char *lastError() const override;
    int32_t sampleRate() const override;

    // Called by the log shim for every illegal opcode this instance's CPU hits.
    void countIllegalOpcode() { ++illegal_opcode_count_; }

private:
    const char *open(const char *path);
    void unload();
    size_t runCoreFrame(int32_t *rate);

    // The core reads the ROM in place, so unload() closes the core first.
    gsf_loader_state rom_;
    // Null unless the latest load succeeded.
    struct mCore *core_ = nullptr;
    GbaOutput output_;
    // One runFrame's worth of core audio, copied out of mGBA's ring buffer.
    std::vector<int16_t> frame_audio_;
    long illegal_opcode_count_ = 0;
    // Always a string literal.
    const char *last_error_ = nullptr;
};

#endif //CHIPBOX_GBA_H
