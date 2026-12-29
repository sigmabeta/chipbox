#include "2sf.h"

void TwosfInstance::loadFile(const char *path) {
    ChipboxLoadLock lock(chipboxLoadMutex());
    last_error_ = nullptr;

    xsf_.reset(xsf_create());
    const int result = xsf_ ? xsf_start(xsf_.get(), path) : -2;
    if (result == 0) {
        return;
    }
    last_error_ = result == -1 ? "Not a valid 2SF file." : "Out of memory?!";
    xsf_.reset();
}

int32_t TwosfInstance::generateBuffer(int16_t *target, int32_t frames) {
    const int generated = xsf_ ? xsf_gen(xsf_.get(), target, frames) : 0;
    if (generated > 0) {
        return generated;
    }
    if (last_error_ == nullptr) {
        last_error_ = "Failed to generate any audio.";
    }
    return 0;
}

const char *TwosfInstance::lastError() const {
    return last_error_;
}

int32_t TwosfInstance::sampleRate() const {
    return 44100;
}
