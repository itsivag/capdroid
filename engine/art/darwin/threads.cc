// Numbers and priorities for threads as Linux has them, and Java's code expects them.
// A thread's number: the first thread's is the process's, all fit in 22 bits, which ART counts on. macOS's own grow past that within days.
// They are unique in the process, not on the whole Mac.
#include <errno.h>
#include <mach/mach.h>
#include <pthread.h>
#include <signal.h>
#include <string.h>
#include <sys/resource.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <mutex>
#include <unordered_map>

#undef getpriority
#undef setpriority

namespace {

struct Record {
  pthread_t thread;
  int nice;
};

struct Table {
  std::mutex lock;
  std::unordered_map<int, Record> threads;
};

Table& table() {
  static Table* all = new Table();  // never freed: threads may end after main
  return *all;
}

struct Entry {
  int id = 0;
  ~Entry() {
    if (id != 0) {
      std::lock_guard<std::mutex> hold(table().lock);
      table().threads.erase(id);
    }
  }
};

}  // namespace

extern "C" int capdroid_gettid() {
  static std::atomic<unsigned> next{0};
  thread_local int id = 0;
  if (id == 0) {
    id = pthread_main_np() ? getpid() : 100000 + static_cast<int>(next.fetch_add(1) % 4000000);  // macOS's processes stay below 100000
    thread_local Entry entry;
    entry.id = id;
    std::lock_guard<std::mutex> hold(table().lock);
    table().threads[id] = {pthread_self(), 0};
  }
  return id;
}

extern "C" int capdroid_getpriority(int which, id_t who) {
  int id = who == 0 ? capdroid_gettid() : static_cast<int>(who);
  if (which == PRIO_PROCESS) {
    std::lock_guard<std::mutex> hold(table().lock);
    auto found = table().threads.find(id);
    if (found != table().threads.end()) {
      return found->second.nice;
    }
  }
  return getpriority(which, who);
}

extern "C" int capdroid_setpriority(int which, id_t who, int nice) {
  int id = who == 0 ? capdroid_gettid() : static_cast<int>(who);
  if (which == PRIO_PROCESS) {
    std::lock_guard<std::mutex> hold(table().lock);
    auto found = table().threads.find(id);
    if (found != table().threads.end()) {
      found->second.nice = std::clamp(nice, -20, 19);
      thread_precedence_policy_data_t policy = {-found->second.nice};
      thread_policy_set(pthread_mach_thread_np(found->second.thread), THREAD_PRECEDENCE_POLICY, reinterpret_cast<thread_policy_t>(&policy),
                        THREAD_PRECEDENCE_POLICY_COUNT);
      return 0;
    }
  }
  return setpriority(which, who, nice);
}

// macOS lets a thread name only itself. To name another, it is sent a signal and does so from there. The signal's handler is what it was
// before as soon as that is done, as code of an app may have it (crates/bionic sends Linux's SIGPWR on it).
namespace {
char wanted_name[16];
std::atomic<bool> named{false};
void name_self(int) {
  pthread_setname_np(wanted_name);
  named.store(true);
}
}  // namespace

extern "C" void capdroid_name_thread(pthread_t thread, const char* name) {
  static std::mutex one_at_a_time;
  std::lock_guard<std::mutex> hold(one_at_a_time);
  strlcpy(wanted_name, name, sizeof(wanted_name));
  named.store(false);
  struct sigaction mine = {}, before;
  mine.sa_handler = name_self;
  mine.sa_flags = SA_RESTART;
  sigemptyset(&mine.sa_mask);
  sigaction(SIGINFO, &mine, &before);
  if (pthread_kill(thread, SIGINFO) == 0) {
    for (int i = 0; i < 1000 && !named.load(); ++i) {
      usleep(100);  // a thread that blocks the signal keeps its old name
    }
  }
  sigaction(SIGINFO, &before, nullptr);
}

// The app's user and group on its phone, see include/capdroid_identity.h
extern "C" __attribute__((visibility("default"))) uid_t capdroid_identity[2] = {static_cast<uid_t>(-1), static_cast<uid_t>(-1)};
