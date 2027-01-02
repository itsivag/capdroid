// The part of libmeminfo that android.os.Process uses. Pss counts pages shared through Linux's smaps, which macOS does not have:
// the process's physical footprint is the nearest figure, and only for one's own user's processes.
#pragma once
#include <libproc.h>
#include <cstdint>

namespace android::meminfo {
class ProcMemInfo {
public:
    explicit ProcMemInfo(int pid) : mPid(pid) {}
    bool SmapsOrRollupPss(uint64_t* kib) const {
        rusage_info_v2 usage;
        if (proc_pid_rusage(mPid, RUSAGE_INFO_V2, reinterpret_cast<rusage_info_t*>(&usage)) != 0) return false;
        *kib = usage.ri_phys_footprint / 1024;
        return true;
    }

private:
    int mPid;
};
}  // namespace android::meminfo
