#include <jni.h>

extern int calls;
JNIEXPORT jint JNICALL Java_dev_apkbox_onloadtest_Main_calls(JNIEnv *env, jclass c) { return calls; }
