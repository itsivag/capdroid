// What loader.c needs of natives.c and video.c.
#include <jni.h>
int registerNatives(JNIEnv *env, jclass class);
int registerWatch(JNIEnv *env, jclass class);
int registerVideo(JNIEnv *env, jclass frames);
