// The user that the app has on its phone. macOS knows only the Mac's user, whom the files belong to; Android tells apps apart by theirs.
#pragma once
#include <dlfcn.h>
#include <errno.h>
#include <sys/types.h>
#include <unistd.h>

/** The app's user and group, if it has been set: art/darwin/threads.cc has it, and the engine sets it before the app's own code runs. */
static inline uid_t capdroid_identity_of(int group) {
  static const volatile uid_t* set;
  if (set == NULL) set = (const volatile uid_t*)dlsym(RTLD_DEFAULT, "capdroid_identity");
  if (set != NULL && set[0] != (uid_t)-1) return set[group];
  return group ? getgid() : getuid();
}
/** Whose a file is: what belongs to the Mac's user belongs to the app. */
static inline uid_t capdroid_owner(uid_t user) { return user == getuid() ? capdroid_identity_of(0) : user; }
static inline gid_t capdroid_group(gid_t group, uid_t user) { return user == getuid() ? capdroid_identity_of(1) : group; }

/** The app cannot give its files away, and need not take what it has. */
static inline int capdroid_chown_checked(uid_t user, gid_t group) {
  if ((user == (uid_t)-1 || user == capdroid_identity_of(0)) && (group == (gid_t)-1 || group == capdroid_identity_of(1) || group >= 50000
      || group == capdroid_identity_of(1) + 10000)) return 0;   // the last is the group of the app's caches
  errno = EPERM;
  return -1;
}
#define getuid() capdroid_identity_of(0)
#define geteuid() capdroid_identity_of(0)
#define getgid() capdroid_identity_of(1)
#define getegid() capdroid_identity_of(1)
