#include "Usf.h"
#include <chipbox_psf_io.h>
#include "usf/usf.h"

#include <cstdlib>
#include <cstring>
#include <strings.h>

namespace {

struct usf_loader_state {
    void *emu_state;
    int enable_compare;
    int enable_fifo_full;
};

int usf_loader(void *context, const uint8_t *exe, size_t exe_size,
               const uint8_t *reserved, size_t reserved_size) {
    auto *state = static_cast<usf_loader_state *>(context);
    if (exe_size > 0) {
        return -1;
    }
    return usf_upload_section(state->emu_state, reserved, reserved_size);
}

int usf_info(void *context, const char *name, const char *value) {
    auto *state = static_cast<usf_loader_state *>(context);
    if (strcasecmp(name, "_enablecompare") == 0 && strlen(value)) {
        state->enable_compare = 1;
    } else if (strcasecmp(name, "_enablefifofull") == 0 && strlen(value)) {
        state->enable_fifo_full = 1;
    }
    return 0;
}

} // namespace

UsfInstance::~UsfInstance() {
    unload();
}

void UsfInstance::unload() {
    if (state_ != nullptr) {
        usf_shutdown(state_);
        free(state_);
        state_ = nullptr;
    }
    sample_rate_ = kDefaultSampleRate;
}

void UsfInstance::loadFile(const char *path) {
    ChipboxLoadLock lock(chipboxLoadMutex());
    unload();
    error_.clear();

    state_ = malloc(usf_get_state_size());
    if (state_ == nullptr) {
        error_ = "Failed to allocate USF state.";
        return;
    }
    usf_clear(state_);

    // Cycle-accurate (LLE) RSP audio for best compatibility.
    usf_set_hle_audio(state_, 0);

    usf_loader_state loader{};
    loader.emu_state = state_;

    if (psf_load(path, &psf_file_system, 0x21,
                 usf_loader, &loader,
                 usf_info, &loader,
                 1, nullptr, nullptr) < 0) {
        error_ = "Invalid USF file";
        unload();
        return;
    }

    usf_set_compare(state_, loader.enable_compare);
    usf_set_fifo_full(state_, loader.enable_fifo_full);

    // Force one DMA block to determine the ROM's native sample rate.
    const char *err = usf_render(state_, nullptr, 0, &sample_rate_);
    if (err != nullptr) {
        error_ = err;
        unload();
    }
}

int32_t UsfInstance::generateBuffer(int16_t *target, int32_t frames) {
    if (state_ == nullptr) {
        if (error_.empty()) {
            error_ = "Cannot generate audio: emulator not loaded.";
        }
        return 0;
    }

    const char *err = usf_render(state_, target, frames, &sample_rate_);
    if (err != nullptr) {
        error_ = err;
        return 0;
    }
    return frames;
}

const char *UsfInstance::lastError() const {
    return error_.empty() ? nullptr : error_.c_str();
}

int32_t UsfInstance::sampleRate() const {
    return sample_rate_;
}
