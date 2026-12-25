// The local time as an app's own code finds it.
#include <jni.h>
#include <time.h>

JNIEXPORT jstring JNICALL Java_dev_apkbox_zonetest_App_local(JNIEnv *env, jclass c, jlong at) {
    char text[64];
    time_t t = at;
    struct tm local;
    localtime_r(&t, &local);
    strftime(text, sizeof text, "%Y-%m-%d %H:%M %z", &local);
    return (*env)->NewStringUTF(env, text);
}
