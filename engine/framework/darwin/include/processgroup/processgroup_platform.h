#pragma once
#include <sys/types.h>

namespace libprocessgroup_platform {
inline int killProcessGroup(uid_t, pid_t) { return 0; }  // there are no groups to kill
}  // namespace libprocessgroup_platform
