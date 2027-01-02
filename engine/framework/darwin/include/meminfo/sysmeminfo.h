// The part of libmeminfo that android.os.Process uses, from Mach's counters instead of /proc/meminfo. In KiB, as there.
#pragma once
#include <mach/mach.h>
#include <cstdint>
#include <string_view>

namespace android::meminfo {
class SysMemInfo {
public:
    static constexpr std::string_view kMemAvailable = "MemAvailable:", kMemFree = "MemFree:";

    bool ReadMemInfo(size_t count, const std::string_view* tags, uint64_t* out) {
        vm_statistics64_data_t vm;
        mach_msg_type_number_t size = HOST_VM_INFO64_COUNT;
        if (host_statistics64(mach_host_self(), HOST_VM_INFO64, reinterpret_cast<host_info64_t>(&vm), &size) != KERN_SUCCESS) {
            return false;
        }
        for (size_t i = 0; i < count; i++) {
            uint64_t pages = vm.free_count;
            if (tags[i] == kMemAvailable) pages += vm.inactive_count + vm.purgeable_count;
            else if (tags[i] != kMemFree) return false;
            out[i] = pages * (vm_kernel_page_size / 1024);
        }
        return true;
    }
};
}  // namespace android::meminfo
