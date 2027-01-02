// libprocessgroup's scheduling groups, as its build for a host does them: nothing to set, every process is in the foreground.
#include <processgroup/sched_policy.h>
#include <pthread.h>
#include <pthread/qos.h>
#include <sys/sysinfo.h>

extern "C" {
int set_cpuset_policy(int, SchedPolicy) { return 0; }
int set_sched_policy(int, SchedPolicy) { return 0; }
int get_sched_policy(int, SchedPolicy* policy) {
    *policy = SP_FOREGROUND;
    return 0;
}
bool cpusets_enabled() { return false; }
const char* get_sched_policy_name(SchedPolicy) { return "fg"; }
const char* get_sched_policy_profile_name(SchedPolicy) { return "SCHED_SP_FOREGROUND"; }
const char* get_cpuset_policy_profile_name(SchedPolicy) { return "CPUSET_SP_FOREGROUND"; }
}

// Threads' priorities. macOS has classes instead of nice values, and a thread can only set its own: for the calling thread
// (0 or its id) the nearest class is set, and for another one nothing happens. Reading gives the calling thread's last value.
static thread_local int tPriority;

static bool isSelf(pid_t tid) {
    uint64_t self = 0;
    pthread_threadid_np(nullptr, &self);
    return tid == 0 || static_cast<uint64_t>(tid) == self;
}

int androidSetThreadPriority(pid_t tid, int priority) {
    if (!isSelf(tid)) return 0;
    tPriority = priority;
    pthread_set_qos_class_self_np(priority >= 10 ? QOS_CLASS_UTILITY : priority < 0 ? QOS_CLASS_USER_INTERACTIVE : QOS_CLASS_DEFAULT, 0);
    return 0;
}

int androidGetThreadPriority(pid_t tid) {
    return isSelf(tid) ? tPriority : 0;
}
