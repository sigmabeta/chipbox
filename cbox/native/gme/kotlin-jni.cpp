#include <jni.h>
#include "Gme.h"

// The create, destroy, render, last-error and sample-rate entry points come from the shared bridge.
#define CHIPBOX_JNI_CLASS Java_net_sigmabeta_chipbox_player_emulators_gme_GmeEmulator_
#define CHIPBOX_INSTANCE_CLASS GmeInstance
#include <chipbox_instance_jni.h>

extern "C" {

JNIEXPORT void JNICALL CHIPBOX_JNI_FN(loadInstanceTrack)(
        JNIEnv *env,
        jobject,
        jlong handle,
        jstring java_filename,
        jint track_number
) {
    const char *filename = env->GetStringUTFChars(java_filename, nullptr);
    if (filename == nullptr) {
        return; // The JVM has an OutOfMemoryError pending.
    }
    GmeInstance *instance = chipboxInstance<GmeInstance>(handle);
    instance->guard([&] { instance->loadFile(filename, track_number); });
    env->ReleaseStringUTFChars(java_filename, filename);
}

}
