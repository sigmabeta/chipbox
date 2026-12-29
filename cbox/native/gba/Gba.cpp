#include "Gba.h"

#include <algorithm>
#include <climits>
#include <cstdarg>
#include <cstring>

#include <chipbox_psf_io.h>

#include <mgba/core/core.h>
#include <mgba/core/log.h>
#include <mgba-util/audio-buffer.h>
#include <mgba-util/vfs.h>

// How much of the track loadFile() renders before it settles the output rate.
// GSF drivers set their mixing rate during init; across 100 games the last
// change landed 0.27 s in, so ~0.5 s (30 frames at 59.73 Hz) leaves headroom.
static const int kPrerollFrames = 30;

// The output rate is the driver's settled rate, capped here. Nearly every GSF
// settles at 65536 or 32768 Hz; the rare 131072/262144 Hz driver is resampled
// down so it doesn't cost 2-4x the cache space and speaker work.
static const int32_t kMaxOutputRate = 65536;

// What mGBA starts at, used if the pre-roll produced no audio at all.
static const int32_t kDefaultRate = 32768;

static const char *const kDerailError =
        "GSF file appears corrupt or unsupported: the emulated GBA CPU "
        "hit an illegal opcode and produced no audio.";

// --- GBA log shim: silence mGBA, detect a derailed CPU -----------------------
//
// mGBA has one logger for the whole library. Without one it prints every line to
// stdout, and it logs prolifically: per-frame "GBA DMA: Starting DMA ..." (INFO)
// and "GBA BIOS: SWI: ..." (DEBUG) lines. The shim below prints nothing.
//
// It also watches for the derail signature: a corrupt or unsupported GSF ROM
// sends the emulated ARM core off into unmapped memory, where mGBA reads its
// 0xE710B710 sentinel and raises an undefined-instruction exception on every
// step -- GBAIllegal logs "Illegal opcode: %08x" (WARN) and the track renders
// pure silence. A healthy track hits zero of these; a derail hits ~10^5/s. The
// shim counts them for the instance that is running, so generateBuffer can fail
// the track via lastError() once a buffer is both silent and saw one.

// The instance whose core is running on this thread, or null. mGBA logs from
// inside runFrame, so this is the instance a line belongs to.
static thread_local GbaInstance *running_instance = nullptr;

static void chipbox_gba_log(struct mLogger *, int, enum mLogLevel, const char *format, va_list) {
    if (running_instance && format && strncmp(format, "Illegal opcode", 14) == 0) {
        running_instance->countIllegalOpcode();
    }
}

// Installs the shim on the first load. Other instances read the logger while
// they render, so it is never set again.
static void install_log_shim() {
    static struct mLogger logger = { chipbox_gba_log, nullptr };
    if (mLogGetContext() != &logger) {
        mLogSetDefaultLogger(&logger);
    }
}

// True if every sample in the just-rendered buffer is zero. Paired with the
// illegal-opcode signal, this distinguishes a derailed (silent) track from a
// healthy one that merely tripped -- and recovered from -- a stray opcode.
static bool is_silent(const int16_t *interleaved, int32_t frames) {
    for (int32_t i = 0; i < frames * 2; ++i) {
        if (interleaved[i] != 0) {
            return false;
        }
    }
    return true;
}

static int gsf_loader(void *, const uint8_t *, size_t, const uint8_t *, size_t);

GbaInstance::~GbaInstance() {
    unload();
}

void GbaInstance::unload() {
    output_.stop();
    if (core_) {
        mCoreConfigDeinit(&core_->config);
        core_->deinit(core_);
        core_ = nullptr;
    }
    rom_.clear();
}

void GbaInstance::loadFile(const char *path) {
    ChipboxLoadLock lock(chipboxLoadMutex());
    unload();
    illegal_opcode_count_ = 0;
    install_log_shim();

    last_error_ = open(path);
    if (last_error_) {
        unload();
    }
}

// Runs one GBA frame and moves the audio it made into frame_audio_. Returns
// the frame count; *rate is the rate the core mixed at.
size_t GbaInstance::runCoreFrame(int32_t *rate) {
    running_instance = this;
    core_->runFrame(core_);
    running_instance = nullptr;
    // Read the rate after the frame: the driver can reprogram SOUNDBIAS at
    // any time, and this is the rate the frame's tail was mixed at.
    *rate = (int32_t) core_->audioSampleRate(core_);
    struct mAudioBuffer *src = core_->getAudioBuffer(core_);
    const size_t frames = mAudioBufferAvailable(src);
    frame_audio_.resize(frames * GbaOutput::kChannels);
    return mAudioBufferRead(src, frame_audio_.data(), frames);
}

const char *GbaInstance::open(const char *path) {
    int ret = psf_load(
            path,
            &psf_file_system,
            0x22,
            gsf_loader,
            &rom_,
            0,
            0,
            0,
            0,
            0
    );
    if (ret < 0 || rom_.data_size > UINT_MAX) {
        return "Invalid GSF";
    }

    struct VFile *rom = VFileFromConstMemory(rom_.data, rom_.data_size);
    if (!rom) {
        return "Bad allocation.";
    }

    struct mCore *core = mCoreFindVF(rom);
    if (!core) {
        rom->close(rom);
        return "Invalid GSF";
    }

    if (!core->init(core)) {
        free(core);
        rom->close(rom);
        return "Bad allocation.";
    }
    mCoreInitConfig(core, NULL);
    core_ = core;

    if (!core->loadROM(core, rom)) {
        // The GBA core lets go of a ROM it can't map. The Game Boy core keeps
        // it, and closes it when unload() deinitializes the core.
        if (core->platform(core) == mPLATFORM_GBA) {
            rom->close(rom);
        }
        return "Invalid GSF";
    }
    core->reset(core);

    // Pre-roll: render the driver's init so the output rate is the one it
    // settles on. The audio is kept and becomes the start of the track.
    struct Chunk {
        int32_t rate;
        size_t offset;
        size_t frames;
    };
    std::vector<int16_t> preroll;
    std::vector<Chunk> chunks;
    for (int i = 0; i < kPrerollFrames; ++i) {
        int32_t rate;
        const size_t frames = runCoreFrame(&rate);
        if (frames == 0) {
            continue;
        }
        if (!chunks.empty() && chunks.back().rate == rate) {
            chunks.back().frames += frames;
        } else {
            chunks.push_back({rate, preroll.size() / GbaOutput::kChannels, frames});
        }
        preroll.insert(preroll.end(), frame_audio_.begin(), frame_audio_.end());
    }

    // A derailed ROM shows up here first: illegal opcodes and nothing but
    // silence for the whole pre-roll. See generateBuffer for the reasoning.
    if (illegal_opcode_count_ > 0 &&
        is_silent(preroll.data(), (int32_t) (preroll.size() / GbaOutput::kChannels))) {
        return kDerailError;
    }

    const int32_t settled = chunks.empty() ? kDefaultRate : chunks.back().rate;
    output_.start(std::min(settled, kMaxOutputRate));
    for (const Chunk &chunk : chunks) {
        output_.feed(preroll.data() + chunk.offset * GbaOutput::kChannels,
                     chunk.frames, chunk.rate);
    }
    return nullptr;
}

int32_t GbaInstance::generateBuffer(int16_t *target, int32_t wanted) {
    if (!core_) {
        if (!last_error_) {
            last_error_ = "No track loaded";
        }
        return 0;
    }

    const long illegal_before = illegal_opcode_count_;

    while ((int32_t) output_.queued() < wanted) {
        int32_t rate;
        const size_t frames = runCoreFrame(&rate);
        output_.feed(frame_audio_.data(), frames, rate);
    }

    int32_t frames = (int32_t) output_.read(target, wanted);

    // An illegal opcode means the CPU executed something that isn't an
    // instruction -- in practice a corrupt or unsupported ROM that has run off
    // into junk memory. Fail as soon as it happens, but only when this buffer
    // also came out silent: a healthy driver that trips a stray undefined
    // opcode recovers via the BIOS handler and keeps producing audio, and we
    // won't kill a track that's actually playing. A derailed ROM hits illegal
    // opcodes AND emits silence every buffer, so this catches it on the first
    // one. Returning 0 frames matches the PSF wrapper's on-error convention.
    if (!last_error_ && illegal_opcode_count_ > illegal_before &&
        is_silent(target, frames)) {
        last_error_ = kDerailError;
        return 0;
    }

    return frames;
}

const char *GbaInstance::lastError() const {
    return last_error_;
}

int32_t GbaInstance::sampleRate() const {
    // Fixed by loadFile()'s pre-roll for the whole track, so it's safe to read
    // before any frames are generated.
    return output_.outputRate() != 0 ? output_.outputRate() : kDefaultRate;
}

inline unsigned get_le32(void const *p) {
    return (unsigned) ((unsigned char const *) p)[3] << 24 |
           (unsigned) ((unsigned char const *) p)[2] << 16 |
           (unsigned) ((unsigned char const *) p)[1] << 8 |
           (unsigned) ((unsigned char const *) p)[0];
}

static int gsf_loader(void *context, const uint8_t *exe, size_t exe_size,
               const uint8_t *reserved, size_t reserved_size) {
    if (exe_size < 12) return -1;

    struct gsf_loader_state *state = (struct gsf_loader_state *) context;

    unsigned char *iptr;
    unsigned isize;
    unsigned char *xptr;
    unsigned xentry = get_le32(exe + 0);
    unsigned xsize = get_le32(exe + 8);
    unsigned xofs = get_le32(exe + 4) & 0x1ffffff;
    if (xsize < exe_size - 12) return -1;
    if (!state->entry_set) {
        state->entry = xentry;
        state->entry_set = 1;
    }
    {
        iptr = state->data;
        isize = state->data_size;
        state->data = 0;
        state->data_size = 0;
    }
    if (!iptr) {
        unsigned rsize = xofs + xsize;
        {
            rsize -= 1;
            rsize |= rsize >> 1;
            rsize |= rsize >> 2;
            rsize |= rsize >> 4;
            rsize |= rsize >> 8;
            rsize |= rsize >> 16;
            rsize += 1;
        }
        iptr = (unsigned char *) malloc(rsize + 10);
        if (!iptr)
            return -1;
        memset(iptr, 0, rsize + 10);
        isize = rsize;
    } else if (isize < xofs + xsize) {
        unsigned rsize = xofs + xsize;
        {
            rsize -= 1;
            rsize |= rsize >> 1;
            rsize |= rsize >> 2;
            rsize |= rsize >> 4;
            rsize |= rsize >> 8;
            rsize |= rsize >> 16;
            rsize += 1;
        }
        xptr = (unsigned char *) realloc(iptr, xofs + rsize + 10);
        if (!xptr) {
            free(iptr);
            return -1;
        }
        iptr = xptr;
        isize = rsize;
    }
    memcpy(iptr + xofs, exe + 12, xsize);
    {
        state->data = iptr;
        state->data_size = isize;
    }
    return 0;
}
