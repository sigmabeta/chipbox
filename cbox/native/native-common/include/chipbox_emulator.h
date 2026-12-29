// One emulator instance: the native contract behind an `Emulator` object.
//
// A core subclasses ChipboxEmulator under a name of its own (`GmeInstance`, `VgmInstance`, ...),
// owns all of its state as members and releases it in the destructor. `load` is on the subclass,
// because its arguments vary. The header knows nothing of JNI or Emscripten: chipbox_instance_jni.h
// and chipbox_instance_web.h are the two bridges over it.
//
// Threading: one instance is driven by one thread at a time; different instances may run at once.
// Creating, loading and destroying an instance hold chipboxLoadMutex(), so a shared table built
// during a load, a use counter or a one-time init needs no locking of its own. Rendering never holds
// it, so nothing written while rendering may be shared between instances.
//
// Visibility: every core library compiles its own copy of this header and they all share a process,
// so everything here is hidden (CHIPBOX_HIDDEN). Otherwise the weak definitions could be merged
// across libraries (GNU unique symbols on Linux, weak coalescing on macOS). Mark subclasses too.

#ifndef CHIPBOX_EMULATOR_H
#define CHIPBOX_EMULATOR_H

#include <cstdint>
#include <mutex>
#include <new>

#if defined(_WIN32)
// A DLL binds its own symbols; the MinGW compiler warns about the attribute.
#define CHIPBOX_HIDDEN
#else
#define CHIPBOX_HIDDEN __attribute__((visibility("hidden")))
#endif

class CHIPBOX_HIDDEN ChipboxEmulator {
public:
    ChipboxEmulator() = default;
    virtual ~ChipboxEmulator() = default;

    ChipboxEmulator(const ChipboxEmulator &) = delete;
    ChipboxEmulator &operator=(const ChipboxEmulator &) = delete;

    // Fills `target` with up to `frames` interleaved stereo frames; returns the frames produced.
    virtual int32_t generateBuffer(int16_t *target, int32_t frames) = 0;

    // The latest load or render error, or null. Valid until the next call on this instance.
    virtual const char *lastError() const = 0;

    // The output rate in Hz. Must be safe, and a plausible rate, after a failed load too.
    virtual int32_t sampleRate() const = 0;

    // Non-fatal notes from the latest generateBuffer call, or null.
    virtual const char *diagnostics() { return nullptr; }
};

// This library's load mutex. Every `load` takes it first; chipboxCreate and chipboxDestroy take it
// themselves, so constructors and destructors must not.
CHIPBOX_HIDDEN inline std::mutex &chipboxLoadMutex() {
    static std::mutex mutex;
    return mutex;
}

using ChipboxLoadLock = std::lock_guard<std::mutex>;

// A new, unloaded instance, or null when out of memory.
template <class Instance>
CHIPBOX_HIDDEN ChipboxEmulator *chipboxCreate() {
    ChipboxLoadLock lock(chipboxLoadMutex());
    return new (std::nothrow) Instance();
}

// Releases an instance and everything it owns. Null is ignored.
CHIPBOX_HIDDEN inline void chipboxDestroy(ChipboxEmulator *instance) {
    ChipboxLoadLock lock(chipboxLoadMutex());
    delete instance;
}

#endif //CHIPBOX_EMULATOR_H
