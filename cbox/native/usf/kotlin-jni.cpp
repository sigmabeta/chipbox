#include <jni.h>
#include "Usf.h"

#ifndef __ANDROID__
#include "rsp_lle/vector_test.h"
#endif

// The create, destroy, render, last-error and sample-rate entry points come from the shared bridge.
#define CHIPBOX_JNI_CLASS Java_net_sigmabeta_chipbox_player_emulators_usf_UsfEmulator_
#define CHIPBOX_INSTANCE_CLASS UsfInstance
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
    UsfInstance *instance = chipboxInstance<UsfInstance>(handle);
    instance->guard([&] { instance->loadFile(filename); });
    env->ReleaseStringUTFChars(java_filename, filename);
}

#ifndef __ANDROID__
// Host test seam: lets UsfVectorTest run RSP vector instructions through the scalar code and through the
// code this CPU uses. The arrays are the ones usf_vector_test describes.
JNIEXPORT jint JNICALL
Java_net_sigmabeta_chipbox_abrender_UsfVectorTest_runVectorForTest(
        JNIEnv *env,
        jobject,
        jboolean scalar,
        jintArray java_instructions,
        jshortArray java_values
) {
    const jsize count = env->GetArrayLength(java_instructions);
    if (env->GetArrayLength(java_values) != count * USF_VECTOR_TEST_VALUES) return -1;
    jint *instructions = env->GetIntArrayElements(java_instructions, nullptr);
    jshort *values = env->GetShortArrayElements(java_values, nullptr);
    jint result = -1;
    if (instructions && values) {
        result = usf_vector_test(scalar, reinterpret_cast<const uint32_t *>(instructions), values, count);
    }
    if (values) env->ReleaseShortArrayElements(java_values, values, 0);
    if (instructions) env->ReleaseIntArrayElements(java_instructions, instructions, JNI_ABORT);
    return result;
}
#endif

}
