#include "droidexe_native.h"

#include <jni.h>
#include <sys/stat.h>
#include <unistd.h>

extern "C" JNIEXPORT jint JNICALL
Java_com_droidexe_app_core_NativeBridge_nativeSetPidAffinity(
    JNIEnv* /* env */, jobject /* thiz */, jint pid, jlong cpu_mask) {
    return droidexe_set_pid_affinity(static_cast<pid_t>(pid), static_cast<uint64_t>(cpu_mask));
}

extern "C" JNIEXPORT jint JNICALL
Java_com_droidexe_app_core_NativeBridge_nativeSetSelfAffinity(
    JNIEnv* /* env */, jobject /* thiz */, jlong cpu_mask) {
    return droidexe_set_self_affinity(static_cast<uint64_t>(cpu_mask));
}

extern "C" JNIEXPORT jint JNICALL
Java_com_droidexe_app_core_NativeBridge_nativeChmodExec(
    JNIEnv* env, jobject /* thiz */, jstring path) {
    const char* c_path = env->GetStringUTFChars(path, nullptr);
    int rc = droidexe_chmod_recursive_exec(c_path);
    env->ReleaseStringUTFChars(path, c_path);
    return rc;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_droidexe_app_core_NativeBridge_nativeCreateSymlink(
    JNIEnv* env, jobject /* thiz */, jstring target, jstring link_path) {
    const char* c_target = env->GetStringUTFChars(target, nullptr);
    const char* c_link = env->GetStringUTFChars(link_path, nullptr);
    int rc = droidexe_create_symlink(c_target, c_link);
    env->ReleaseStringUTFChars(target, c_target);
    env->ReleaseStringUTFChars(link_path, c_link);
    return rc;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_droidexe_app_core_NativeBridge_nativeKillProcessGroup(
    JNIEnv* /* env */, jobject /* thiz */, jint pgid, jint grace_ms) {
    return droidexe_kill_process_group(static_cast<pid_t>(pgid), grace_ms);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_droidexe_app_core_NativeBridge_nativeHasKgsl(
    JNIEnv* /* env */, jobject /* thiz */) {
    return droidexe_probe_kgsl_device() == 1 ? JNI_TRUE : JNI_FALSE;
}
