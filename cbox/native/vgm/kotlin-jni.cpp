#include <jni.h>
#include "Vgm.h"

// The create, destroy, render, last-error and sample-rate entry points come from the shared bridge.
#define CHIPBOX_JNI_CLASS Java_net_sigmabeta_chipbox_player_emulators_vgm_VgmEmulator_
#define CHIPBOX_INSTANCE_CLASS VgmInstance
#include <chipbox_instance_jni.h>

extern "C" {

JNIEXPORT void JNICALL CHIPBOX_JNI_FN(loadInstance)(
        JNIEnv *env,
        jobject,
        jlong handle,
        jstring java_filename
) {
    const char *filename = env->GetStringUTFChars(java_filename, nullptr);
    if (filename == nullptr) {
        return; // The JVM has an OutOfMemoryError pending.
    }
    VgmInstance *instance = chipboxInstance<VgmInstance>(handle);
    instance->guard([&] { instance->loadFile(filename); });
    env->ReleaseStringUTFChars(java_filename, filename);
}

}
