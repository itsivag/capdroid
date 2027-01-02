// libprocessgroup puts processes into Linux's cgroups. There are none, and as in its build for a host, asking succeeds.
#pragma once
#include <processgroup/sched_policy.h>
#include <sys/types.h>
#include <initializer_list>
#include <string>
#include <vector>
#include <string_view>

inline bool SetTaskProfiles(pid_t, std::initializer_list<std::string_view>, bool = false) { return true; }
inline bool SetProcessProfiles(uid_t, pid_t, std::initializer_list<std::string_view>) { return true; }
inline bool SetProcessProfilesCached(uid_t, pid_t, std::initializer_list<std::string_view>) { return true; }
inline int createProcessGroup(uid_t, int, bool = false) { return 0; }
inline bool SetUserProfiles(uid_t, const std::vector<std::string>&) { return true; }
inline bool CgroupGetAttributePath(const std::string&, std::string*) { return false; }
inline bool sendSignalToProcessGroup(uid_t, pid_t, int) { return false; }  // there is no group to reach
inline void removeAllEmptyProcessGroups() {}
