// What loader.c needs of natives.c, video.c and microphone.c.
#include <jni.h>
int registerNatives(JNIEnv *env, jclass class);
int registerWatch(JNIEnv *env, jclass class);
int registerVideo(JNIEnv *env, jclass frames);
void registerMicrophone(JNIEnv *env, jclass class);
