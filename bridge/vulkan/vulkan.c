// A Vulkan without a device. apksim has no libvulkan.so, and an app whose own code is linked to it does not even load.
// With this one it loads, asks for Vulkan, and hears what Android says on a phone whose hardware has none. Then it can use
// OpenGL. Without an instance, there is nothing that an app could pass to the other functions; they are here to be found.
#include <stddef.h>
#include <string.h>
#include <vulkan/vulkan.h>

VKAPI_ATTR VkResult VKAPI_CALL vkCreateInstance(const VkInstanceCreateInfo *info, const VkAllocationCallbacks *a, VkInstance *instance) {
    if (instance) *instance = VK_NULL_HANDLE;
    return VK_ERROR_INCOMPATIBLE_DRIVER;
}
VKAPI_ATTR VkResult VKAPI_CALL vkEnumerateInstanceVersion(uint32_t *version) { *version = VK_API_VERSION_1_0; return VK_SUCCESS; }
VKAPI_ATTR VkResult VKAPI_CALL vkEnumerateInstanceExtensionProperties(const char *layer, uint32_t *n, VkExtensionProperties *all) {
    *n = 0;
    return layer ? VK_ERROR_LAYER_NOT_PRESENT : VK_SUCCESS;
}
VKAPI_ATTR VkResult VKAPI_CALL vkEnumerateInstanceLayerProperties(uint32_t *n, VkLayerProperties *all) { *n = 0; return VK_SUCCESS; }
VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vkGetInstanceProcAddr(VkInstance instance, const char *name) {
#define IS(f) if (!strcmp(name, #f)) return (PFN_vkVoidFunction)f;
    IS(vkCreateInstance) IS(vkEnumerateInstanceVersion) IS(vkEnumerateInstanceExtensionProperties) IS(vkEnumerateInstanceLayerProperties) IS(vkGetInstanceProcAddr)
    return NULL;
}

/** All others. Each returns this error; those that return nothing are fine with it. */
__attribute__((used)) static VkResult none(void) { return VK_ERROR_INITIALIZATION_FAILED; }
#define NONE(name) __asm__(".globl " #name "\n.type " #name ", %function\n.set " #name ", none");
#include "names.h"
