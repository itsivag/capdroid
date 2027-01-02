// android.os.Debug: memory figures of this process, from the Mach kernel and malloc. Linux's split of pages into Dalvik,
// native and other, shared and private, does not exist here: the whole footprint counts as "other" private dirty memory,
// which the totals add up. The GPU, dmabuf and zram figures are zero since there are none. The dump methods are not here.
#include <libproc.h>
#include <malloc/malloc.h>
#include <mach/mach.h>
#include <meminfo/sysmeminfo.h>
#include <nativehelper/JNIHelp.h>
#include <sys/sysinfo.h>
#include <unistd.h>

#include "core_jni_helpers.h"

namespace android {
namespace {

jfieldID otherPss, otherRss, otherPrivateDirty;

bool usage(int pid, rusage_info_v2* out) {
    return proc_pid_rusage(pid, RUSAGE_INFO_V2, reinterpret_cast<rusage_info_t*>(out)) == 0;
}

jlong pssKb(int pid) {
    rusage_info_v2 u;
    return usage(pid, &u) ? u.ri_phys_footprint / 1024 : 0;
}

jlong rssKb(int pid) {
    rusage_info_v2 u;
    return usage(pid, &u) ? u.ri_resident_size / 1024 : 0;
}

jboolean memoryInfo(JNIEnv* env, jclass, jint pid, jobject info) {
    rusage_info_v2 u;
    if (!usage(pid, &u)) return JNI_FALSE;
    env->SetIntField(info, otherPss, u.ri_phys_footprint / 1024);
    env->SetIntField(info, otherPrivateDirty, u.ri_phys_footprint / 1024);
    env->SetIntField(info, otherRss, u.ri_resident_size / 1024);
    return JNI_TRUE;
}

malloc_statistics_t heap() {
    malloc_statistics_t statistics{};
    malloc_zone_statistics(nullptr, &statistics);
    return statistics;
}

jlong none(JNIEnv*, jclass) { return 0; }

// into the arrays some callers pass: the first element gets the value, the rest stay zero
void fill(JNIEnv* env, jlongArray array, jlong value) {
    if (array != nullptr && env->GetArrayLength(array) > 0) env->SetLongArrayRegion(array, 0, 1, &value);
}

void memInfo(JNIEnv* env, jclass, jlongArray out) {
    struct sysinfo total;
    uint64_t free = 0, available = 0;
    android::meminfo::SysMemInfo smi;
    const std::string_view tags[] = {android::meminfo::SysMemInfo::kMemFree, android::meminfo::SysMemInfo::kMemAvailable};
    uint64_t values[2] = {};
    if (out == nullptr || sysinfo(&total) != 0 || !smi.ReadMemInfo(2, tags, values)) return;
    // Debug.MEMINFO_TOTAL, _FREE and _AVAILABLE, in KiB
    const std::pair<int, jlong> set[] = {{0, static_cast<jlong>(total.totalram / 1024)}, {1, static_cast<jlong>(values[0])},
                                         {19, static_cast<jlong>(values[1])}};
    for (const auto& [at, value] : set) {
        if (at < env->GetArrayLength(out)) env->SetLongArrayRegion(out, at, 1, &value);
    }
}

}  // namespace

int register_android_os_Debug(JNIEnv* env) {
    jclass info = FindClassOrDie(env, "android/os/Debug$MemoryInfo");
    const JNINativeMethod methods[] = {
            {"getMemoryInfo", "(Landroid/os/Debug$MemoryInfo;)V",
             (void*)+[](JNIEnv* env, jclass c, jobject out) { memoryInfo(env, c, getpid(), out); }},
            {"getMemoryInfo", "(ILandroid/os/Debug$MemoryInfo;)Z", (void*)memoryInfo},
            {"getNativeHeapSize", "()J", (void*)+[](JNIEnv*, jclass) -> jlong { return heap().size_allocated; }},
            {"getNativeHeapAllocatedSize", "()J", (void*)+[](JNIEnv*, jclass) -> jlong { return heap().size_in_use; }},
            {"getNativeHeapFreeSize", "()J",
             (void*)+[](JNIEnv*, jclass) -> jlong { auto h = heap(); return h.size_allocated - h.size_in_use; }},
            {"getPss", "()J", (void*)+[](JNIEnv*, jclass) -> jlong { return pssKb(getpid()); }},
            {"getPss", "(I[J[J)J", (void*)+[](JNIEnv* env, jclass, jint pid, jlongArray uss, jlongArray rss) -> jlong {
                 fill(env, uss, pssKb(pid));
                 fill(env, rss, rssKb(pid));
                 return pssKb(pid);
             }},
            {"getRss", "()J", (void*)+[](JNIEnv*, jclass) -> jlong { return rssKb(getpid()); }},
            {"getRss", "(I[J)J", (void*)+[](JNIEnv* env, jclass, jint pid, jlongArray out) -> jlong {
                 fill(env, out, rssKb(pid));
                 return rssKb(pid);
             }},
            {"getMemInfo", "([J)V", (void*)memInfo},
            {"isVmapStack", "()Z", (void*)+[](JNIEnv*, jclass) -> jboolean { return JNI_FALSE; }},
            {"logAllocatorStats", "()Z", (void*)+[](JNIEnv*, jclass) -> jboolean { return JNI_FALSE; }},
            {"getGpuTotalUsageKb", "()J", (void*)none},
            {"getGpuPrivateMemoryKb", "()J", (void*)none},
            {"getDmabufTotalExportedKb", "()J", (void*)none},
            {"getDmabufUserspaceKb", "()J", (void*)none},
            {"getDmabufMappedSizeKb", "()J", (void*)none},
            {"getDmabufHeapTotalExportedKb", "()J", (void*)none},
            {"getDmabufHeapPoolsSizeKb", "()J", (void*)none},
            {"getKernelCmaUsageKb", "()J", (void*)none},
            {"getZramFreeKb", "()J", (void*)none},
    };
    // looking up fields initializes the class, so after registering
    int result = RegisterMethodsOrDie(env, "android/os/Debug", methods, NELEM(methods));
    otherPss = GetFieldIDOrDie(env, info, "otherPss", "I");
    otherRss = GetFieldIDOrDie(env, info, "otherRss", "I");
    otherPrivateDirty = GetFieldIDOrDie(env, info, "otherPrivateDirty", "I");
    return result;
}

}  // namespace android
