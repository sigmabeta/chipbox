// The JNI bridge over ChipboxEmulator, for the Kotlin `NativeEmulator` base class.
//
// An instance is a `jlong` handle that Kotlin passes to every call; native code never reads it from a
// Java field, whose name R8 may change. Kotlin makes no call without a handle.
//
// A core's kotlin-jni.cpp defines CHIPBOX_JNI_CLASS (its JNI prefix, trailing underscore included)
// and CHIPBOX_INSTANCE_CLASS (its ChipboxEmulator subclass), then includes this header. It writes its
// own load entry point, because the arguments vary: it gets the instance from chipboxInstance<T>() and
// loads inside its guard(), as renderInstance renders. An exception must not reach the JVM.

#ifndef CHIPBOX_INSTANCE_JNI_H
#define CHIPBOX_INSTANCE_JNI_H

#include <jni.h>

#include "chipbox_emulator.h"

#ifndef CHIPBOX_JNI_CLASS
#error "Define CHIPBOX_JNI_CLASS (e.g. Java_..._GmeEmulator_) before including chipbox_instance_jni.h"
#endif
#ifndef CHIPBOX_INSTANCE_CLASS
#error "Define CHIPBOX_INSTANCE_CLASS (e.g. GmeInstance) before including chipbox_instance_jni.h"
#endif

#define CHIPBOX_JNI_PASTE_(a, b) a##b
#define CHIPBOX_JNI_PASTE(a, b) CHIPBOX_JNI_PASTE_(a, b)
#define CHIPBOX_JNI_FN(suffix) CHIPBOX_JNI_PASTE(CHIPBOX_JNI_CLASS, suffix)

// The instance behind a handle. A handle always holds a ChipboxEmulator pointer, so the cast to the
// subclass starts from that type.
template <class Instance = ChipboxEmulator>
CHIPBOX_HIDDEN Instance *chipboxInstance(jlong handle) {
    return static_cast<Instance *>(reinterpret_cast<ChipboxEmulator *>(handle));
}

extern "C" {

JNIEXPORT jlong JNICALL CHIPBOX_JNI_FN(createInstance)(JNIEnv *, jobject) {
    return reinterpret_cast<jlong>(chipboxCreate<CHIPBOX_INSTANCE_CLASS>());
}

JNIEXPORT void JNICALL CHIPBOX_JNI_FN(destroyInstance)(JNIEnv *, jobject, jlong handle) {
    chipboxDestroy(chipboxInstance(handle));
}

JNIEXPORT jint JNICALL CHIPBOX_JNI_FN(renderInstance)(
        JNIEnv *env,
        jobject,
        jlong handle,
        jshortArray java_array,
        jint frames
) {
    jshort *target = env->GetShortArrayElements(java_array, nullptr);
    if (target == nullptr) {
        return 0; // The JVM has an OutOfMemoryError pending.
    }
    ChipboxEmulator *instance = chipboxInstance(handle);
    int32_t written = 0;
    instance->guard([&] { written = instance->generateBuffer(target, frames); });
    env->ReleaseShortArrayElements(java_array, target, 0);
    return written;
}

JNIEXPORT jstring JNICALL CHIPBOX_JNI_FN(instanceLastError)(JNIEnv *env, jobject, jlong handle) {
    const char *error = chipboxInstance(handle)->error();
    return error == nullptr ? nullptr : env->NewStringUTF(error);
}

JNIEXPORT jint JNICALL CHIPBOX_JNI_FN(instanceSampleRate)(JNIEnv *, jobject, jlong handle) {
    return chipboxInstance(handle)->sampleRate();
}

}

#endif //CHIPBOX_INSTANCE_JNI_H
