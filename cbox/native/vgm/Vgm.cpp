#include "Vgm.h"

#include "player/vgmplayer.hpp"
#include "utils/FileLoader.h"
#include "utils/MemoryLoader.h"

namespace {
constexpr uint32_t kSampleRate = 44100;
// Internal mix buffer size in samples (frames). Must be >= the largest single
// Render call we will ever issue. Render() clamps to this internally.
constexpr uint32_t kInternalBufferFrames = 4096;
}

void VgmInstance::loadFile(const char *path) {
    ChipboxLoadLock lock(chipboxLoadMutex());
    unload();
    loader_.reset(FileLoader_Init(path));
    finishLoad(loader_ ? start() : "FileLoader_Init failed");
}

void VgmInstance::loadData(const uint8_t *data, int32_t size) {
    ChipboxLoadLock lock(chipboxLoadMutex());
    unload();
    file_.assign(data, data + size);
    loader_.reset(MemoryLoader_Init(file_.data(), static_cast<uint32_t>(file_.size())));
    finishLoad(loader_ ? start() : "MemoryLoader_Init failed");
}

void VgmInstance::unload() {
    player_.reset();
    loader_.reset();
    file_.clear();
}

void VgmInstance::finishLoad(const char *error) {
    last_error_ = error;
    if (error) {
        unload();
    }
}

const char *VgmInstance::start() {
    if (DataLoader_Load(loader_.get())) {
        return "DataLoader_Load failed";
    }

    player_ = std::make_unique<PlayerA>();
    player_->RegisterPlayerEngine(new VGMPlayer());

    // Chipbox's Emulator base class owns track-length tracking and triggers
    // end-of-track itself; libvgm should render indefinitely. Disable the
    // per-loop fade-out and silence trim that PlayerA applies by default
    // (loopCount=2, which calls FadeOut() and ultimately sets PLAYSTATE_FIN,
    // making Render() short-circuit — playera.cpp:580, 633).
    PlayerA::Config cfg = player_->GetConfiguration();
    cfg.loopCount = 0;
    cfg.fadeSmpls = 0;
    cfg.endSilenceSmpls = 0;
    player_->SetConfiguration(cfg);

    if (player_->SetOutputSettings(kSampleRate, 2, 16, kInternalBufferFrames)) {
        return "SetOutputSettings failed";
    }
    if (player_->LoadFile(loader_.get())) {
        return "LoadFile failed";
    }
    // Starts the sound chips, which builds their shared tables.
    return player_->Start() ? "Start failed" : nullptr;
}

int32_t VgmInstance::generateBuffer(int16_t *target, int32_t frames) {
    if (!player_) {
        if (!last_error_) {
            last_error_ = "No track loaded";
        }
        return 0;
    }
    // PlayerA::Render takes a byte count and returns bytes written.
    // 16-bit stereo => 4 bytes per frame.
    uint32_t bytesWritten = player_->Render(static_cast<uint32_t>(frames) * 4u, target);
    return static_cast<int32_t>(bytesWritten / 4u);
}

const char *VgmInstance::lastError() const {
    return last_error_;
}

int32_t VgmInstance::sampleRate() const {
    return static_cast<int32_t>(kSampleRate);
}
