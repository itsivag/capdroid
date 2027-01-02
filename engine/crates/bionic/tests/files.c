// Files, directories, their information, the phone's paths, /proc
#define _GNU_SOURCE
#include <dirent.h>
#include <fcntl.h>
#include <ftw.h>
#include <limits.h>
#include <stdlib.h>
#include <sys/file.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/statfs.h>
#include <sys/statvfs.h>
#include <sys/sysinfo.h>
#include <sys/utsname.h>
#include <sys/system_properties.h>
#include <sys/resource.h>
#include <sys/auxv.h>
#include <stdio_ext.h>
#include <time.h>
#include <unistd.h>
#include "check.h"

static int visited;
static int visit(const char* p, const struct stat* s, int kind, struct FTW* w) {
  visited++;
  return 0;
}
static int only_txt(const struct dirent* e) { return strstr(e->d_name, ".txt") != 0; }

int test(void) {
  CHECK(sizeof(struct stat) == 128);
  mkdir("/data/t", 0700);
  unlink("/data/t/a.txt"), unlink("/data/t/b.txt"), unlink("/data/t/link"), rmdir("/data/t/sub");
  errno = 0;
  CHECK(open("/data/t/none", O_RDONLY) == -1 && errno == ENOENT);
  int fd = open("/data/t/a.txt", O_CREAT | O_EXCL | O_RDWR, 0640);
  CHECK(fd >= 0);
  CHECK(open("/data/t/a.txt", O_CREAT | O_EXCL, 0640) == -1 && errno == EEXIST);
  CHECK(write(fd, "hello world", 11) == 11 && lseek(fd, 0, SEEK_SET) == 0);
  char b[PATH_MAX];
  CHECK(read(fd, b, 100) == 11 && !memcmp(b, "hello world", 11));
  CHECK(pread(fd, b, 5, 6) == 5 && !memcmp(b, "world", 5));
  struct stat s;
  CHECK(fstat(fd, &s) == 0 && s.st_size == 11 && S_ISREG(s.st_mode) && (s.st_mode & 0777) == 0640 && s.st_nlink == 1);
  CHECK(s.st_mtime > time(0) - 60 && s.st_uid == getuid() && s.st_blksize > 0);
  CHECK(stat("/data/t", &s) == 0 && S_ISDIR(s.st_mode));
  CHECK(fstatat(AT_FDCWD, "/data/t/a.txt", &s, 0) == 0 && s.st_size == 11);
  CHECK((fcntl(fd, F_GETFL) & O_ACCMODE) == O_RDWR);
  CHECK(fcntl(fd, F_SETFL, O_APPEND | O_NONBLOCK) == 0 && (fcntl(fd, F_GETFL) & (O_APPEND | O_NONBLOCK)) == (O_APPEND | O_NONBLOCK));
  struct flock lock = {.l_type = F_WRLCK, .l_whence = SEEK_SET, .l_start = 0, .l_len = 4};
  CHECK(fcntl(fd, F_SETLK, &lock) == 0 && (lock.l_type = F_UNLCK, fcntl(fd, F_SETLK, &lock)) == 0);
  // (macOS has one kind of lock where Linux has two: flock and fcntl locks of one file exclude each other)
  CHECK(flock(fd, LOCK_EX) == 0 && flock(fd, LOCK_UN) == 0);
  int ready = -1;
  lseek(fd, 0, SEEK_SET);
  CHECK(ioctl(fd, FIONREAD, &ready) == 0 && ready == 11);
  CHECK(ftruncate(fd, 5) == 0 && fsync(fd) == 0 && fdatasync(fd) == 0);
  void* m = mmap(0, 4096, PROT_READ, MAP_PRIVATE, fd, 0);
  CHECK(m != MAP_FAILED && !memcmp(m, "hello", 5) && munmap(m, 4096) == 0);
  CHECK(close(fd) == 0 && close(fd) == -1 && errno == EBADF);

  CHECK(rename("/data/t/a.txt", "/data/t/b.txt") == 0 && access("/data/t/b.txt", R_OK | W_OK) == 0 && access("/data/t/a.txt", F_OK) == -1);
  CHECK(symlink("b.txt", "/data/t/link") == 0 && readlink("/data/t/link", b, sizeof b) == 5 && lstat("/data/t/link", &s) == 0 && S_ISLNK(s.st_mode));
  CHECK(realpath("/data/t/link", b) && !strcmp(b, "/data/t/b.txt"));
  CHECK(chdir("/data/t") == 0 && getcwd(b, sizeof b) && !strcmp(b, "/data/t") && chdir("/") == 0);
  CHECK(mkdir("/data/t/sub", 0700) == 0 && mkdir("/data/t/sub", 0700) == -1 && errno == EEXIST);
  CHECK(rmdir("/data/t") == -1 && errno == ENOTEMPTY);

  DIR* d = opendir("/data/t");
  CHECK(d);
  int found = 0;
  struct dirent* e;
  while ((e = readdir(d))) {
    if (!strcmp(e->d_name, "b.txt")) found += e->d_type == DT_REG;
    if (!strcmp(e->d_name, "sub")) found += 10 * (e->d_type == DT_DIR);
  }
  CHECK(found == 11 && dirfd(d) >= 0);
  rewinddir(d);
  CHECK(readdir(d) && closedir(d) == 0);
  struct dirent** list;
  CHECK(scandir("/data/t", &list, only_txt, alphasort) == 1 && !strcmp(list[0]->d_name, "b.txt"));
  free(list[0]), free(list);
  CHECK(nftw("/data/t", visit, 8, FTW_PHYS) == 0 && visited == 4);

  FILE* f = fopen("/data/t/b.txt", "w+e");
  CHECK(f && fputs("line one\nline two\n", f) >= 0 && fprintf(f, "%d\n", 3) == 2 && fseek(f, 0, SEEK_SET) == 0);
  CHECK(fgets(b, sizeof b, f) && !strcmp(b, "line one\n") && ftell(f) == 9);
  char* line = 0;
  size_t room = 0;
  CHECK(getline(&line, &room, f) == 9 && !strcmp(line, "line two\n"));
  free(line);
  CHECK(fgetc(f) == '3' && ungetc('3', f) == '3' && getc(f) == '3' && getc(f) == '\n' && getc(f) == EOF && feof(f) && !ferror(f));
  CHECK(__fsetlocking(f, FSETLOCKING_BYCALLER) >= 0 && fileno(f) >= 0 && fclose(f) == 0);
  CHECK(!fopen("/data/t/none/x", "r") && errno == ENOENT);

  strcpy(b, "/data/t/tmpXXXXXX");
  fd = mkstemp(b);
  CHECK(fd >= 0 && !strstr(b, "XXXXXX") && !strncmp(b, "/data/t/tmp", 11) && access(b, F_OK) == 0 && unlink(b) == 0);
  close(fd);
  struct statfs sf;
  struct statvfs sv;
  CHECK(statfs("/data", &sf) == 0 && sf.f_bsize > 0 && sf.f_blocks > sf.f_bavail && statvfs("/data", &sv) == 0 && sv.f_frsize > 0 && sv.f_blocks > 0);

  // /proc
  f = fopen("/proc/self/maps", "r");
  CHECK(f);
  int mine = 0;
  while (fgets(b, sizeof b, f)) {
    unsigned long from, to;
    CHECK(sscanf(b, "%lx-%lx", &from, &to) == 2);
    if ((unsigned long)&test >= from && (unsigned long)&test < to) mine = strstr(b, "libfiles.so") && strstr(b, "r-xp");
  }
  CHECK(mine && fclose(f) == 0);
  fd = open("/proc/self/status", O_RDONLY);
  int n = read(fd, b, sizeof b - 1);
  CHECK(n > 0);
  b[n] = 0;
  CHECK(strstr(b, "TracerPid:\t0") && strstr(b, "VmRSS:") && close(fd) == 0);
  CHECK(stat("/proc/cpuinfo", &s) == 0 && access("/proc/meminfo", R_OK) == 0 && access("/proc/self/cmdline", F_OK) == 0);
  CHECK((d = opendir("/proc/self/task")) && readdir(d) && readdir(d) && (e = readdir(d)) && atoi(e->d_name) == gettid() && closedir(d) == 0);
  f = fopen("/sys/devices/system/cpu/present", "r");
  int first, last;
  CHECK(f && fscanf(f, "%d-%d", &first, &last) == 2 && first == 0 && last == sysconf(_SC_NPROCESSORS_CONF) - 1 && fclose(f) == 0);
  CHECK(readlink("/proc/self/exe", b, sizeof b) > 0);
  fd = open("/data/t/b.txt", O_RDONLY);
  char p[64];
  sprintf(p, "/proc/self/fd/%d", fd);
  CHECK((n = readlink(p, b, sizeof b)) > 0 && !strncmp(b + n - 5, "b.txt", 5) && close(fd) == 0);

  struct utsname u;
  struct sysinfo si;
  struct rlimit rl;
  struct rusage ru;
  CHECK(uname(&u) == 0 && !strcmp(u.sysname, "Linux") && !strcmp(u.machine, "aarch64") && sysinfo(&si) == 0 && si.totalram > 1u << 30 && si.mem_unit == 1);
  CHECK(getpagesize() == 16384 && sysconf(_SC_PAGESIZE) == 16384 && sysconf(_SC_CLK_TCK) == 100 && getauxval(AT_PAGESZ) == 16384 && (getauxval(AT_HWCAP) & 2));
  CHECK(getrlimit(RLIMIT_NOFILE, &rl) == 0 && rl.rlim_cur > 10 && getrlimit(RLIMIT_STACK, &rl) == 0 && getrusage(RUSAGE_SELF, &ru) == 0 && ru.ru_maxrss > 100 && ru.ru_maxrss < 1 << 24);
  CHECK(__system_property_get("ro.build.version.sdk", b) == 2 && !strcmp(b, "37") && __system_property_get("no.such", b) == 0);
  CHECK(__system_property_get("ro.vendor.api_level", b) == 6 && !strcmp(b, "202604"));
  extern int memfd_create(const char*, unsigned);
  int mem = memfd_create("page", 1 | 2); /* MFD_CLOEXEC | MFD_ALLOW_SEALING */
  CHECK(mem >= 0 && ftruncate(mem, 4096) == 0 && fcntl(mem, 1034) == 0);
  CHECK(fcntl(mem, 1033, 2 | 4) == 0 && (fcntl(mem, 1034) & (2 | 4)) == (2 | 4));
  errno = 0;
  CHECK(ftruncate(mem, 8192) == -1 && errno == EPERM);
  int copy = dup(mem);
  CHECK(copy >= 0 && fcntl(copy, 1034) == fcntl(mem, 1034) && close(copy) == 0);
  CHECK(fcntl(mem, 1033, 0x10) == 0);
  errno = 0;
  CHECK(write(mem, "x", 1) == -1 && errno == EPERM && mmap(0, 4096, PROT_READ | PROT_WRITE, MAP_SHARED, mem, 0) == MAP_FAILED && errno == EPERM);
  CHECK(close(mem) == 0);
  errno = 0;
  CHECK(memfd_create("bad", ~0u) == -1 && errno == EINVAL);
  mem = memfd_create("map", 1 | 2);
  CHECK(mem >= 0 && ftruncate(mem, 4096) == 0);
  struct stat ms;
  CHECK(fstat(mem, &ms) == 0 && ms.st_size == 4096);
  char* mapped = mmap(0, 4096, PROT_READ | PROT_WRITE, MAP_SHARED, mem, 0);
  CHECK(mapped != MAP_FAILED);
  mapped[0] = 'Z';
  CHECK(mapped[0] == 'Z' && munmap(mapped, 4096) == 0 && close(mem) == 0);
  CHECK(__system_property_find("ro.product.cpu.abi") && !__system_property_find("no.such"));

  unlink("/data/t/b.txt"), unlink("/data/t/link"), rmdir("/data/t/sub");
  CHECK(rmdir("/data/t") == 0);
  return 0;
}
