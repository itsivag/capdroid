// What an app's own code hears about cameras.
#include <jni.h>
#include <stdio.h>
#include <camera/NdkCameraManager.h>
#include <camera/NdkCameraDevice.h>

JNIEXPORT jstring JNICALL Java_dev_apkbox_cameratest_Ndk_look(JNIEnv *env, jclass c) {
    ACameraManager *manager = ACameraManager_create();
    ACameraIdList *list = NULL; ACameraMetadata *all = (void *)1; ACameraDevice *device = (void *)1;
    ACameraManager_AvailabilityCallbacks calls = {0}; ACameraDevice_StateCallbacks states = {0};
    int listed = ACameraManager_getCameraIdList(manager, &list), known = ACameraManager_getCameraCharacteristics(manager, "0", &all);
    int opened = ACameraManager_openCamera(manager, "0", &states, &device), told = ACameraManager_registerAvailabilityCallback(manager, &calls);
    char text[200];
    snprintf(text, sizeof text, "%s %d %d %d %d %s %d %s %d", manager ? "manager" : "null", listed, list ? list->numCameras : -1, list && list->cameraIds, known, all ? "?" : "null", opened, device ? "?" : "null", told);
    if (list) ACameraManager_deleteCameraIdList(list);
    ACameraManager_delete(manager);
    return (*env)->NewStringUTF(env, text);
}
