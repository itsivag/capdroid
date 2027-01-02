#include <jni.h>
#include <stdio.h>
#include <zlib.h>
#include <android/log.h>

JNIEXPORT jstring JNICALL Java_Main_zipped(JNIEnv* env, jclass c, jstring text) {
  const char* t = (*env)->GetStringUTFChars(env, text, 0);
  Bytef packed[64], back[64] = {0};
  uLongf packed_size = sizeof packed, size = sizeof back;
  char out[80] = "failed";
  if (compress(packed, &packed_size, (const Bytef*)t, 5) == Z_OK && uncompress(back, &size, packed, packed_size) == Z_OK)
    snprintf(out, sizeof out, "ZIPPED %s", back);
  __android_log_print(ANDROID_LOG_INFO, "guest", "%s %d %.1f", out, 1, 2.5);
  (*env)->ReleaseStringUTFChars(env, text, t);
  return (*env)->NewStringUTF(env, out);
}
