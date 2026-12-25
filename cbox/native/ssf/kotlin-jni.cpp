#include <jni.h>
#include "Ssf.h"
#include "Core/arm.h"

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

// Host test seam: lets SsfArmShiftTest run encoded ARM instructions through the core's
// decoder and inspect the resulting registers and CPSR.
JNIEXPORT jint JNICALL
Java_net_sigmabeta_chipbox_abrender_SsfArmShiftTest_executeArmForTest(
        JNIEnv *env,
        jobject thiz,
        jintArray java_memory,
        jintArray java_registers,
        jint cpsr
) {
    jint memory_words = env->GetArrayLength(java_memory);
    if (memory_words <= 0 || memory_words > 128) return -1;
    uint32 memory[128] = {};
    uint32 registers[16] = {};
    env->GetIntArrayRegion(java_memory, 0, memory_words, (jint *) memory);
    env->GetIntArrayRegion(java_registers, 0, 16, (jint *) registers);
    uint32 new_cpsr = (uint32) cpsr;
    sint32 result = arm_execute_for_test(
            memory, (uint32) memory_words, registers, &new_cpsr);
    if (result < 0) return -1;
    env->SetIntArrayRegion(java_registers, 0, 16, (const jint *) registers);
    return (jint) new_cpsr;
}

}
