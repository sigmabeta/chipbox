#include <jni.h>
#include <cstring>
#include "chipbox_vgmstream.h"

// The create, destroy, render, last-error and sample-rate entry points come from the shared bridge.
#define CHIPBOX_JNI_CLASS Java_net_sigmabeta_chipbox_player_emulators_vgmstream_VgmstreamEmulator_
#define CHIPBOX_INSTANCE_CLASS VgmstreamInstance
#include <chipbox_instance_jni.h>

extern "C" {

// vgmstream formats can carry multiple subsongs; the subsong index rides in as the track number
// (like GmeEmulator's).
JNIEXPORT void JNICALL CHIPBOX_JNI_FN(loadInstanceTrack)(
        JNIEnv *env,
        jobject,
        jlong handle,
        jstring java_filename,
        jint subsong
) {
    const char *filename = env->GetStringUTFChars(java_filename, nullptr);
    if (filename == nullptr) {
        return; // The JVM has an OutOfMemoryError pending.
    }
    VgmstreamInstance *instance = chipboxInstance<VgmstreamInstance>(handle);
    instance->guard([&] { instance->loadFile(filename, subsong); });
    env->ReleaseStringUTFChars(java_filename, filename);
}

// Returns vgmstream's supported extensions minus the "common" ones (wav/ogg/mp3/...), so the
// emulator's provider gate is sourced from vgmstream itself. Used to pick this emulator (kept last
// in the provider list, so existing chiptune emulators win shared extensions). Scanning does not
// use this: the scanner is pure Kotlin and ships its own vendored-list mirror in
// `readers/StreamedExtensions.kt`.
JNIEXPORT jobjectArray JNICALL CHIPBOX_JNI_FN(getSupportedExtensionsInternal)(JNIEnv *env, jobject) {
    int all_count = 0;
    const char *const *all = get_supported_extensions(&all_count);
    int common_count = 0;
    const char *const *common = get_common_extensions(&common_count);

    jclass string_class = env->FindClass("java/lang/String");
    // Over-allocate to all_count; trailing nulls are fine for callers that filter, but we compact.
    int kept = 0;
    for (int i = 0; i < all_count; ++i) {
        bool is_common = false;
        for (int j = 0; j < common_count; ++j) {
            if (strcmp(all[i], common[j]) == 0) { is_common = true; break; }
        }
        if (!is_common) ++kept;
    }

    jobjectArray result = env->NewObjectArray(kept, string_class, nullptr);
    int out = 0;
    for (int i = 0; i < all_count; ++i) {
        bool is_common = false;
        for (int j = 0; j < common_count; ++j) {
            if (strcmp(all[i], common[j]) == 0) { is_common = true; break; }
        }
        if (is_common) continue;
        jstring s = env->NewStringUTF(all[i]);
        env->SetObjectArrayElement(result, out++, s);
        env->DeleteLocalRef(s);
    }
    return result;
}

}
