// Only android_os_Debug.h includes it, for a helper that android.os.Process does not call.
#pragma once
#include <meminfo/sysmeminfo.h>
namespace android::meminfo {
struct MemUsage {
    uint64_t pss = 0, swap_pss = 0, private_dirty = 0, private_clean = 0, shared_dirty = 0, shared_clean = 0;
};
}  // namespace android::meminfo
