#include "ncsf.h"

#include <chipbox_psf_io.h>

#include "Core/sseqplayer/Player.h"
#include "Core/sseqplayer/SDAT.h"

#include <cstring>
#include <exception>
#include <memory>
#include <string>
#include <vector>

namespace {

// NCSF is a PSF-family format (header "PSF" + version byte 0x25) targeting the Nintendo DS.
// Unlike 2SF, it is not ARM emulation: the PSF "program" section is a Nitro Composer SDAT
// archive (sequences + instrument banks + wave samples) and the PSF "reserved" section holds
// the index of the SSEQ to play. We hand the assembled SDAT to the SSEQ Player, a software
// emulation of the DS's 16 sound channels (by Naram Qashat / CyberBotX, after fincs' FeOS
// Sound System), and pull stereo PCM from it.
const uint32_t NCSF_VERSION = 0x25;
const int32_t SAMPLE_RATE = 44100;
const uint32_t BYTES_PER_STEREO_FRAME = 4; // 2 channels * 16-bit

// Accumulated across the _lib chain by psf_load's callback.
struct LoaderState {
    std::vector<uint8_t> rom; // the assembled SDAT
    uint32_t sseq = 0;        // index of the sequence to play
};

// psf_load delivers each chain member's decompressed exe + reserved bodies, deepest _lib first.
// For NCSF the exe body is the SDAT (carried by the .ncsflib) and the reserved body is the
// little-endian SSEQ index (carried by the .minincsf). Overlay exe at offset 0 so the
// highest-priority file wins, matching every other PSF assembler.
int ncsf_loader(void *context, const uint8_t *exe, size_t exe_size,
                const uint8_t *reserved, size_t reserved_size) {
    auto *state = static_cast<LoaderState *>(context);
    if (exe && exe_size) {
        if (state->rom.size() < exe_size) {
            state->rom.resize(exe_size);
        }
        memcpy(state->rom.data(), exe, exe_size);
    }
    if (reserved && reserved_size >= sizeof(uint32_t)) {
        state->sseq = get_le32(reserved);
    }
    return 0;
}

// Smallest power of two >= n. The SSEQ Player reads the SDAT through PseudoFile's unchecked
// operator[]; padding the backing buffer up to a power of two (zero-filled) gives slack against
// reads that run slightly past a section's declared end.
size_t round_up_pow2(size_t n) {
    size_t p = 1;
    while (p && p < n) {
        p <<= 1;
    }
    return p ? p : n;
}

} // namespace

NcsfInstance::NcsfInstance() = default;

NcsfInstance::~NcsfInstance() = default;

void NcsfInstance::unload() {
    player_.reset();
    sdat_.reset();
    rom_.clear();
    rom_.shrink_to_fit();
}

void NcsfInstance::loadFile(const char *path) {
    ChipboxLoadLock lock(chipboxLoadMutex());
    unload();
    error_.clear();

    LoaderState loader;
    if (psf_load(path, &psf_file_system, NCSF_VERSION,
                 ncsf_loader, &loader,
                 nullptr, nullptr, 0, nullptr, nullptr) < 0) {
        error_ = "Not a valid NCSF file.";
        return;
    }

    if (loader.rom.empty()) {
        error_ = "NCSF contains no SDAT data.";
        return;
    }

    rom_ = std::move(loader.rom);
    rom_.resize(round_up_pow2(rom_.size()), 0);

    try {
        PseudoFile file;
        file.data = &rom_;
        sdat_ = std::make_unique<SDAT>(file, loader.sseq);

        player_ = std::make_unique<Player>();
        player_->sampleRate = SAMPLE_RATE;
        player_->interpolation = INTERPOLATION_SINC;
        if (!player_->Setup(sdat_->sseq.get())) {
            error_ = "Failed to set up NCSF player.";
            unload();
            return;
        }
        player_->Timer(); // prime the emulation
    } catch (const std::exception &e) {
        error_ = std::string("Failed to parse SDAT: ") + e.what();
        unload();
    }
}

int32_t NcsfInstance::generateBuffer(int16_t *target, int32_t frames) {
    if (!player_) {
        if (error_.empty()) {
            error_ = "Cannot generate audio: emulator not loaded.";
        }
        return 0;
    }

    const size_t bytes = static_cast<size_t>(frames) * BYTES_PER_STEREO_FRAME;
    sample_buffer_.resize(bytes);
    player_->GenerateSamples(sample_buffer_, 0, frames);
    memcpy(target, sample_buffer_.data(), bytes);

    return frames;
}

const char *NcsfInstance::lastError() const {
    return error_.empty() ? nullptr : error_.c_str();
}

int32_t NcsfInstance::sampleRate() const {
    return SAMPLE_RATE;
}
