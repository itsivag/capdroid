// The key map of the phone's keyboard, from Android's own file.
#include <input/KeyCharacterMap.h>
#include <jni.h>

#include "android_view_KeyCharacterMap.h"

extern "C" JNIEXPORT jobject Java_capdroid_engine_Keyboard_map(JNIEnv* env, jclass, jint device, jstring file) {
    const char* path = env->GetStringUTFChars(file, nullptr);
    auto map = android::KeyCharacterMap::load(path, android::KeyCharacterMap::Format::BASE);
    env->ReleaseStringUTFChars(file, path);
    return android::android_view_KeyCharacterMap_create(env, device, map.ok() ? std::move(*map) : nullptr);
}
