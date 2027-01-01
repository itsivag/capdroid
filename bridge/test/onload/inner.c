// Has a JNI_OnLoad, which also counts for a library that needs this one and has none, as on Android.
#include <jni.h>

int calls;
JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) { calls++; return JNI_VERSION_1_6; }
