// Uses libandroid.so and has no JNI_OnLoad.
#include <android/looper.h>
#include <jni.h>

JNIEXPORT jboolean JNICALL Java_dev_apkbox_onloadtest_Main_plain(JNIEnv *env, jclass c) { return ALooper_forThread() != NULL; }
