// The camera for an app's own code (libcamera2ndk.so), on a phone that has none. apksim's library says "fine" to everything
// and does nothing: an app then reads a list of cameras that is not there, and crashes. A camera here would need AImageReader
// as well, which is as empty in apksim. So this one says what Android says without a camera. Then an app can go without, or take
// the camera of Java, which works. Without a device, nothing can be passed to the other functions; they are here to be found.
#include <stdlib.h>
#include <camera/NdkCameraManager.h>
#include <camera/NdkCameraMetadata.h>

struct ACameraManager { int unused; };

ACameraManager *ACameraManager_create(void) { return calloc(1, sizeof(ACameraManager)); }
void ACameraManager_delete(ACameraManager *manager) { free(manager); }
camera_status_t ACameraManager_getCameraIdList(ACameraManager *manager, ACameraIdList **list) {
    if (!manager || !list) return ACAMERA_ERROR_INVALID_PARAMETER;
    static const char *none[1];
    if (!(*list = calloc(1, sizeof(ACameraIdList)))) return ACAMERA_ERROR_NOT_ENOUGH_MEMORY;
    (*list)->cameraIds = none;
    return ACAMERA_OK;
}
void ACameraManager_deleteCameraIdList(ACameraIdList *list) { free(list); }
/** Nothing ever becomes available, so there is nobody to tell. */
static camera_status_t callback(ACameraManager *manager, const void *callbacks) { return manager && callbacks ? ACAMERA_OK : ACAMERA_ERROR_INVALID_PARAMETER; }
camera_status_t ACameraManager_registerAvailabilityCallback(ACameraManager *m, const ACameraManager_AvailabilityCallbacks *c) { return callback(m, c); }
camera_status_t ACameraManager_unregisterAvailabilityCallback(ACameraManager *m, const ACameraManager_AvailabilityCallbacks *c) { return callback(m, c); }
camera_status_t ACameraManager_registerExtendedAvailabilityCallback(ACameraManager *m, const ACameraManager_ExtendedAvailabilityCallbacks *c) { return callback(m, c); }
camera_status_t ACameraManager_unregisterExtendedAvailabilityCallback(ACameraManager *m, const ACameraManager_ExtendedAvailabilityCallbacks *c) { return callback(m, c); }
/** Any name of a camera is a wrong one. */
camera_status_t ACameraManager_getCameraCharacteristics(ACameraManager *m, const char *id, ACameraMetadata **all) {
    if (all) *all = NULL;
    return ACAMERA_ERROR_INVALID_PARAMETER;
}
camera_status_t ACameraManager_openCamera(ACameraManager *m, const char *id, ACameraDevice_StateCallbacks *callbacks, ACameraDevice **device) {
    if (device) *device = NULL;
    return ACAMERA_ERROR_INVALID_PARAMETER;
}

/** All others: those that return a state, and those that return a pointer or a yes. */
__attribute__((used)) static camera_status_t wrong(void) { return ACAMERA_ERROR_INVALID_PARAMETER; }
__attribute__((used)) static void *nothing(void) { return NULL; }
#define WRONG(name) __asm__(".globl " #name "\n.type " #name ", %function\n.set " #name ", wrong");
#define NOTHING(name) __asm__(".globl " #name "\n.type " #name ", %function\n.set " #name ", nothing");
#include "names.h"
