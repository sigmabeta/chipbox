#include <jni.h>
#include "Ssf.h"

// generateBufferInternal / teardownInternal / getLastError /
// getSampleRateInternal come from the shared bridge.
#define CHIPBOX_JNI_CLASS Java_net_sigmabeta_chipbox_player_emulators_ssf_SsfEmulator_
#include <chipbox_jni_bridge.h>

extern "C" {

JNIEXPORT void JNICALL
Java_net_sigmabeta_chipbox_player_emulators_ssf_SsfEmulator_loadTrackInternal(
        JNIEnv *env,
        jobject thiz,
        jstring java_filename
) {
    const char *filename_c_str = env->GetStringUTFChars(java_filename, nullptr);
    loadFile(filename_c_str);
    env->ReleaseStringUTFChars(java_filename, filename_c_str);
}

// Host test seam: lets SsfChannelOrderTest check the render-priority comparator is a total order,
// independent of whether the platform qsort is stable.
JNIEXPORT jint JNICALL
Java_net_sigmabeta_chipbox_abrender_SsfChannelOrderTest_compareRenderPriority(
        JNIEnv *env,
        jobject thiz,
        jint a_channel,
        jint a_priority,
        jint b_channel,
        jint b_priority
) {
    return yam_render_priority_compare_for_test(
            a_channel, a_priority, b_channel, b_priority);
}

}
