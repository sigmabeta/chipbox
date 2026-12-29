#include "Gme.h"

#include <cstring>

#include "gme/Music_Emu.h"
#include "gme/Spc_Emu.h"

namespace {
// Every console but the Super Nintendo renders at whatever rate it is told.
constexpr int32_t kDefaultSampleRate = 44100;
}

GmeInstance::GmeInstance() = default;

GmeInstance::~GmeInstance() = default;

void GmeInstance::loadFile(const char *path, int32_t track) {
    ChipboxLoadLock lock(chipboxLoadMutex());
    emu_.reset();
    finishLoad(openFile(path, track));
}

void GmeInstance::loadData(const uint8_t *data, int32_t size, int32_t track) {
    ChipboxLoadLock lock(chipboxLoadMutex());
    emu_.reset();
    finishLoad(openData(data, size, track));
}

void GmeInstance::finishLoad(const char *error) {
    last_error_ = error;
    if (error) {
        emu_.reset();
    }
}

const char *GmeInstance::openFile(const char *path, int32_t track) {
    gme_type_t file_type = nullptr;
    if (const char *error = gme_identify_file(path, &file_type)) {
        return error;
    }
    if (!file_type) {
        return "Unsupported music type";
    }

    emu_.reset(file_type->new_emu());
    if (!emu_) {
        return "Out of memory";
    }

    bool is_spc = strcmp(file_type->system, "Super Nintendo") == 0;
    if (const char *error = emu_->set_sample_rate(is_spc ? Spc_Emu::native_sample_rate : kDefaultSampleRate)) {
        return error;
    }
    if (const char *error = emu_->load_file(path)) {
        return error;
    }

    gme_set_autoload_playback_limit(emu_.get(), false);
    return emu_->start_track(track);
}

const char *GmeInstance::openData(const uint8_t *data, int32_t size, int32_t track) {
    Music_Emu *emu = nullptr;
    const char *error = gme_open_data(data, size, &emu, kDefaultSampleRate);
    emu_.reset(emu);
    if (error) {
        return error;
    }
    if (!emu_) {
        return "gme_open_data returned null without an error";
    }

    // The type is only known once the data is open, so an SPC is opened again at its own rate. No
    // track has started yet, so nothing is decoded twice.
    if (emu_->type() == gme_spc_type) {
        emu = nullptr;
        error = gme_open_data(data, size, &emu, Spc_Emu::native_sample_rate);
        emu_.reset(emu);
        if (error) {
            return error;
        }
    }

    gme_set_autoload_playback_limit(emu_.get(), false);
    return emu_->start_track(track);
}

int32_t GmeInstance::generateBuffer(int16_t *target, int32_t frames) {
    if (!emu_) {
        if (!last_error_) {
            last_error_ = "No track loaded";
        }
        return 0;
    }
    last_error_ = gme_play(emu_.get(), frames * 2, target);
    return last_error_ ? 0 : frames;
}

const char *GmeInstance::lastError() const {
    return last_error_;
}

int32_t GmeInstance::sampleRate() const {
    return emu_ ? static_cast<int32_t>(emu_->sample_rate()) : kDefaultSampleRate;
}
