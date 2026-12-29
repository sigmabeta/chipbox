#ifndef CHIPBOX_VGMSTREAM_H
#define CHIPBOX_VGMSTREAM_H

#include <chipbox_emulator.h>

#include <cstdint>
#include <memory>
#include <vector>

extern "C" {
#include "libvgmstream.h"
}

// One open vgmstream file and its latest error.
class CHIPBOX_HIDDEN VgmstreamInstance final : public ChipboxEmulator {
public:
    // Opens one subsong of a file. `subsong` is 1-based; 0 means "default / first". A failure is in
    // lastError().
    void loadFile(const char *path, int32_t subsong);

    int32_t generateBuffer(int16_t *target, int32_t frames) override;
    const char *lastError() const override;
    int32_t sampleRate() const override;

private:
    struct StreamDeleter {
        void operator()(libvgmstream_t *stream) const { libvgmstream_free(stream); }
    };

    const char *open(const char *path, int32_t subsong);

    // Null unless the latest load succeeded.
    std::unique_ptr<libvgmstream_t, StreamDeleter> stream_;
    std::vector<int16_t> mono_buffer_; // scratch for up-mixing mono sources to stereo
    // Always a string literal.
    const char *last_error_ = nullptr;
};

// vgmstream's full supported-extension list, and the "common" subset (wav/ogg/mp3/...) that a
// chiptune player usually does NOT want vgmstream to claim. Used to derive the emulator/scanner
// extension gate from vgmstream itself rather than a hand-maintained list. Both are constant, so
// they need no instance.
const char *const *get_supported_extensions(int *count);

const char *const *get_common_extensions(int *count);

#endif //CHIPBOX_VGMSTREAM_H
