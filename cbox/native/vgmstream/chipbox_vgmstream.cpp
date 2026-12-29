#include "chipbox_vgmstream.h"

#include <cstring>

namespace {

// vgmstream decodes "streamed" (prerecorded) game audio — hundreds of PCM/ADPCM formats (ADX,
// HCA, DSP/BRSTM, STRM, FSB, ...). We drive the high-level libvgmstream API: open by path, force
// stereo 16-bit output, and pull PCM. Looping game music is rendered as N loops + a fade, matching
// the length the scanner computes from the same config so chipbox's frame budget lines up.
const double LOOP_COUNT = 2.0;
const double FADE_TIME = 10.0;

// What sampleRate() answers when nothing is loaded.
constexpr int32_t kDefaultSampleRate = 44100;

// vgmstream logs format notes to stdout by default; silence it (Android logcat / desktop noise). The
// logger is shared and read while decoding, so only the first load sets it.
void silenceLog() {
    static const bool silenced = [] {
        libvgmstream_set_log(LIBVGMSTREAM_LOG_LEVEL_NONE, nullptr);
        return true;
    }();
    (void) silenced;
}

} // namespace

void VgmstreamInstance::loadFile(const char *path, int32_t subsong) {
    ChipboxLoadLock lock(chipboxLoadMutex());
    stream_.reset();
    last_error_ = open(path, subsong);
    if (last_error_) {
        stream_.reset();
    }
}

const char *VgmstreamInstance::open(const char *path, int32_t subsong) {
    silenceLog();

    libstreamfile_t *sf = libstreamfile_open_from_stdio(path);
    if (!sf) {
        return "Could not open file.";
    }

    libvgmstream_config_t cfg = {};
    cfg.loop_count = LOOP_COUNT;
    cfg.fade_time = FADE_TIME;
    cfg.auto_downmix_channels = 2;        // fold >2ch down to stereo (chipbox is stereo-only)
    cfg.force_sfmt = LIBVGMSTREAM_SFMT_PCM16;

    const int sub = subsong > 0 ? subsong : 1; // 1..N, 0 = first
    stream_.reset(libvgmstream_create(sf, sub, &cfg));
    libstreamfile_close(sf); // vgmstream re-opens internally as needed

    if (!stream_) {
        return "Unsupported or invalid file.";
    }
    if (stream_->format->channels < 1 || stream_->format->sample_rate <= 0) {
        return "File has no decodable audio.";
    }
    return nullptr;
}

int32_t VgmstreamInstance::generateBuffer(int16_t *target, int32_t frames) {
    if (!stream_) {
        if (!last_error_) {
            last_error_ = "Cannot generate audio: emulator not loaded.";
        }
        return 0;
    }

    const int channels = stream_->format->channels;
    if (channels == 2) {
        // buf must hold channels * sample_size * frames = 2 * 2 * frames bytes = target as-is.
        if (libvgmstream_fill(stream_.get(), target, frames) < 0) {
            last_error_ = "Decode error.";
            return 0;
        }
    } else if (channels == 1) {
        mono_buffer_.resize(frames);
        if (libvgmstream_fill(stream_.get(), mono_buffer_.data(), frames) < 0) {
            last_error_ = "Decode error.";
            return 0;
        }
        for (int32_t i = 0; i < frames; ++i) {
            const int16_t s = mono_buffer_[i];
            target[i * 2] = s;
            target[i * 2 + 1] = s;
        }
    } else {
        // Shouldn't happen (downmix forces <=2), but never hand back uninitialised memory.
        memset(target, 0, static_cast<size_t>(frames) * 2 * sizeof(int16_t));
    }

    // Always report a full buffer (vgmstream zero-fills past EOF); chipbox's per-track frame
    // budget — derived from the scanned length — is what actually ends the track.
    return frames;
}

const char *VgmstreamInstance::lastError() const {
    return last_error_;
}

int32_t VgmstreamInstance::sampleRate() const {
    return stream_ ? stream_->format->sample_rate : kDefaultSampleRate;
}

const char *const *get_supported_extensions(int *count) {
    return libvgmstream_get_extensions(count);
}

const char *const *get_common_extensions(int *count) {
    return libvgmstream_get_common_extensions(count);
}
