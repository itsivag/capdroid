// What an app's own code does before it chooses between Vulkan and OpenGL.
#include <dlfcn.h>
#include <EGL/egl.h>
#include <jni.h>
#include <vulkan/vulkan.h>

#ifdef LINKED   // an app that is linked with Vulkan, and does not start without it
JNIEXPORT jint JNICALL Java_dev_apkbox_vulkantest_Main_linked(JNIEnv *env, jclass c) {
    VkInstanceCreateInfo info = {VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
    VkInstance instance;
    return vkCreateInstance(&info, 0, &instance);
}
#else           // and one that looks for it
JNIEXPORT jint JNICALL Java_dev_apkbox_vulkantest_Main_looked(JNIEnv *env, jclass c) {
    void *library = dlopen("libvulkan.so", RTLD_NOW);
    PFN_vkGetInstanceProcAddr find = library ? (PFN_vkGetInstanceProcAddr) dlsym(library, "vkGetInstanceProcAddr") : 0;
    PFN_vkCreateInstance create = find ? (PFN_vkCreateInstance) find(0, "vkCreateInstance") : 0;
    VkInstanceCreateInfo info = {VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
    VkInstance instance;
    return create ? create(&info, 0, &instance) : 1;
}
JNIEXPORT jint JNICALL Java_dev_apkbox_vulkantest_Main_extensions(JNIEnv *env, jclass c) {
    void *library = dlopen("libvulkan.so", RTLD_NOW);
    PFN_vkEnumerateInstanceExtensionProperties ask = library ? (PFN_vkEnumerateInstanceExtensionProperties) dlsym(library, "vkEnumerateInstanceExtensionProperties") : 0;
    uint32_t count = 9;
    return ask && ask(0, &count, 0) == VK_SUCCESS ? (jint) count : -1;
}
JNIEXPORT jboolean JNICALL Java_dev_apkbox_vulkantest_Main_gl(JNIEnv *env, jclass c) {
    EGLint major, minor;
    return eglInitialize(eglGetDisplay(EGL_DEFAULT_DISPLAY), &major, &minor);
}
#endif
