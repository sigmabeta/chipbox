#include "Ssf.h"

#include <chipbox_psf_io.h>

#include <cstring>
#include <utility>

#include "Core/sega.h"

namespace {

// psflib's merged program image (up to 8 MiB). It must outlive every sdsf_load() callback, and is dead
// once the core has copied it.
struct ProgramImage {
    uint8_t *data = nullptr;
    size_t data_size = 0;

    ~ProgramImage() { free(data); }
};

int sdsf_load(
        void *context,
        const uint8_t *exe,
        size_t exe_size,
        const uint8_t *reserved,
        size_t reserved_size
) {
    if (exe_size < 4) return -1;

    auto *state = static_cast<ProgramImage *>(context);

    uint8_t *dst = state->data;

    if (state->data_size < 4) {
        state->data = dst = (uint8_t *) malloc(exe_size);
        state->data_size = exe_size;
        memcpy(dst, exe, exe_size);
        return 0;
    }

    uint32_t dst_start = get_le32(dst);
    uint32_t src_start = get_le32(exe);

    dst_start &= 0x7fffff;
    src_start &= 0x7fffff;

    uint32_t dst_len = state->data_size - 4;
    uint32_t src_len = exe_size - 4;

    if (dst_len > 0x800000) dst_len = 0x800000;
    if (src_len > 0x800000) src_len = 0x800000;

    if (src_start < dst_start) {
        uint32_t diff = dst_start - src_start;
        state->data_size = dst_len + 4 + diff;
        state->data = dst = (uint8_t *) realloc(dst, state->data_size);
        memmove(dst + 4 + diff, dst + 4, dst_len);
        memset(dst + 4, 0, diff);
        dst_len += diff;
        dst_start = src_start;
        set_le32(dst, dst_start);
    }
    if ((src_start + src_len) > (dst_start + dst_len)) {
        uint32_t diff = (src_start + src_len) - (dst_start + dst_len);
        state->data_size = dst_len + 4 + diff;
        state->data = dst = (uint8_t *) realloc(dst, state->data_size);
        memset(dst + 4 + dst_len, 0, diff);
    }

    memcpy(dst + 4 + (src_start - dst_start), exe + 4, src_len);

    return 0;
}

} // namespace

void SsfInstance::loadFile(const char *path) {
    ChipboxLoadLock lock(chipboxLoadMutex());
    state_.reset();
    last_error_ = open(path);
}

const char *SsfInstance::open(const char *path) {
    const int xsf_version = psf_load(path, &psf_file_system, 0, 0, 0, 0, 0, 0, 0, 0);
    if (xsf_version != 0x11 && xsf_version != 0x12) {
        return "Not a valid SSF file or DSF file.";
    }

    if (sega_init()) {
        return "Sega emulator static initialization failed";
    }

    ProgramImage image;
    if (psf_load(path, &psf_file_system, xsf_version, sdsf_load, &image, 0, 0, 0, 0, 0) != xsf_version) {
        return "Failed to load PSF file.";
    }

    if (image.data == nullptr || image.data_size < 4) {
        return "Loaded file contained no program image.";
    }

    std::unique_ptr<void, Free> state(malloc(sega_get_state_size(xsf_version - 0x10)));
    if (!state) {
        return "Failed to allocate Sega emulator state.";
    }

    sega_clear_state(state.get(), xsf_version - 0x10);

    sega_enable_dsp_dynarec(state.get(), 0);

    const uint32_t start = *(uint32_t *) image.data;
    const uint32_t max_length = (xsf_version == 0x12) ? 0x800000 : 0x80000;
    uint32_t length = image.data_size;
    if (start + (length - 4) > max_length) {
        length = max_length - start + 4;
    }

    // Copies the program into emulator RAM and resets the CPU.
    if (sega_upload_program(state.get(), image.data, length) == -1) {
        return "Failed to upload program.";
    }

    state_ = std::move(state);
    return nullptr;
}

int32_t SsfInstance::generateBuffer(int16_t *target, int32_t frames) {
    if (!state_) {
        if (last_error_ == nullptr) {
            last_error_ = "No track loaded.";
        }
        return 0;
    }

    if (target == nullptr || frames <= 0) {
        last_error_ = "Invalid output buffer.";
        return 0;
    }

    // Render straight into the caller's array: sega_execute never writes more than the
    // requested frame count (it caps *sound_samples and tracks the remaining budget).
    uint32_t frames_produced = static_cast<uint32_t>(frames);
    if (sega_execute(state_.get(), 0x7FFFFFFF, target, &frames_produced) < 0) {
        last_error_ = "Failed to generate any audio.";
        return 0;
    }

    return static_cast<int32_t>(frames_produced);
}

const char *SsfInstance::lastError() const {
    return last_error_;
}

int32_t SsfInstance::sampleRate() const {
    return 44100;
}
