// Sockets over loopback, names, epoll, eventfd, timerfd, poll
#define _GNU_SOURCE
#include <arpa/inet.h>
#include <fcntl.h>
#include <ifaddrs.h>
#include <net/if.h>
#include <netdb.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <poll.h>
#include <pthread.h>
#include <stdlib.h>
#include <sys/epoll.h>
#include <sys/eventfd.h>
#include <sys/socket.h>
#include <sys/timerfd.h>
#include <sys/mman.h>
#include <sys/un.h>
#include <unistd.h>
#include "check.h"

static void* later(void* fd) {
  usleep(20000);
  uint64_t one = 1;
  write((long)fd, &one, 8);
  return 0;
}

static int stream(int family) {
  struct addrinfo hints = {.ai_family = family, .ai_socktype = SOCK_STREAM, .ai_flags = AI_NUMERICSERV}, *list;
  CHECK(getaddrinfo("localhost", "0", &hints, &list) == 0 && list && list->ai_family == family);
  int server = socket(family, SOCK_STREAM | SOCK_CLOEXEC, 0), one = 1;
  CHECK(server >= 0 && setsockopt(server, SOL_SOCKET, SO_REUSEADDR, &one, sizeof one) == 0);
  CHECK(bind(server, list->ai_addr, list->ai_addrlen) == 0 && listen(server, 4) == 0);
  struct sockaddr_storage a;
  socklen_t n = sizeof a;
  CHECK(getsockname(server, (void*)&a, &n) == 0 && a.ss_family == family && n == (family == AF_INET ? 16 : 28));
  int client = socket(family, SOCK_STREAM | SOCK_NONBLOCK, 0);
  CHECK(client >= 0 && setsockopt(client, IPPROTO_TCP, TCP_NODELAY, &one, sizeof one) == 0);
  CHECK(connect(client, (void*)&a, n) == -1 && errno == EINPROGRESS);
  struct pollfd p = {client, POLLOUT, 0};
  CHECK(poll(&p, 1, 2000) == 1 && (p.revents & POLLOUT));
  int error = 1;
  socklen_t size = sizeof error;
  CHECK(getsockopt(client, SOL_SOCKET, SO_ERROR, &error, &size) == 0 && error == 0);
  struct sockaddr_storage peer;
  n = sizeof peer;
  int got = accept4(server, (void*)&peer, &n, SOCK_NONBLOCK);
  CHECK(got >= 0 && peer.ss_family == family);
  char b[64];
  CHECK(recv(got, b, 8, 0) == -1 && errno == EAGAIN);
  CHECK(send(client, "ping", 4, MSG_NOSIGNAL) == 4);
  p = (struct pollfd){got, POLLIN, 0};
  CHECK(poll(&p, 1, 2000) == 1 && recv(got, b, sizeof b, MSG_PEEK) == 4 && recv(got, b, sizeof b, 0) == 4 && !memcmp(b, "ping", 4));
  struct timeval tv = {0, 30000};
  CHECK(fcntl(got, F_SETFL, 0) == 0 && setsockopt(got, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof tv) == 0 && recv(got, b, 8, 0) == -1 && errno == EAGAIN);
  char host[NI_MAXHOST], service[32];
  CHECK(getpeername(client, (void*)&a, &(socklen_t){sizeof a}) == 0 && getnameinfo((void*)&a, family == AF_INET ? 16 : 28, host, sizeof host, service, 32, NI_NUMERICHOST | NI_NUMERICSERV) == 0);
  CHECK(!strcmp(host, family == AF_INET ? "127.0.0.1" : "::1") && atoi(service) > 0);
  CHECK(shutdown(client, SHUT_WR) == 0 && close(client) == 0 && close(got) == 0 && close(server) == 0);
  freeaddrinfo(list);
  return 0;
}

int test(void) {
  if (stream(AF_INET) || stream(AF_INET6)) return 1;
  struct in6_addr six;
  char text[64];
  CHECK(inet_pton(AF_INET6, "fe80::1", &six) == 1 && inet_ntop(AF_INET6, &six, text, sizeof text) && !strcmp(text, "fe80::1"));
  struct addrinfo* list;
  CHECK(getaddrinfo("no.such.host.invalid", 0, 0, &list) == EAI_NONAME && strlen(gai_strerror(EAI_NONAME)) > 0);

  // UDP with messages
  int u = socket(AF_INET, SOCK_DGRAM, 0);
  struct sockaddr_in any = {.sin_family = AF_INET, .sin_addr.s_addr = htonl(INADDR_LOOPBACK)};
  socklen_t n = sizeof any;
  CHECK(bind(u, (void*)&any, n) == 0 && getsockname(u, (void*)&any, &n) == 0);
  struct iovec part = {"datagram", 8};
  struct msghdr m = {.msg_name = &any, .msg_namelen = n, .msg_iov = &part, .msg_iovlen = 1};
  CHECK(sendmsg(u, &m, 0) == 8);
  char b[64];
  struct sockaddr_in from;
  part = (struct iovec){b, sizeof b};
  m = (struct msghdr){.msg_name = &from, .msg_namelen = sizeof from, .msg_iov = &part, .msg_iovlen = 1};
  CHECK(recvmsg(u, &m, 0) == 8 && from.sin_family == AF_INET && from.sin_port == any.sin_port && m.msg_flags == 0);
  close(u);

  // a named local socket in Linux's own namespace, and a descriptor passed over a pair
  int s = socket(AF_UNIX, SOCK_STREAM, 0), c = socket(AF_UNIX, SOCK_STREAM, 0);
  struct sockaddr_un local = {.sun_family = AF_UNIX};
  sprintf(local.sun_path + 1, "capdroid-test-%d", getpid());
  socklen_t length = sizeof(sa_family_t) + 1 + strlen(local.sun_path + 1);
  CHECK(bind(s, (void*)&local, length) == 0 && listen(s, 1) == 0 && connect(c, (void*)&local, length) == 0);
  close(s), close(c);
  int pair[2], pipes[2];
  CHECK(socketpair(AF_UNIX, SOCK_STREAM, 0, pair) == 0 && pipe2(pipes, O_CLOEXEC) == 0);
  char control[CMSG_SPACE(sizeof(int))] = {0};
  part = (struct iovec){"x", 1};
  m = (struct msghdr){.msg_iov = &part, .msg_iovlen = 1, .msg_control = control, .msg_controllen = sizeof control};
  struct cmsghdr* h = CMSG_FIRSTHDR(&m);
  h->cmsg_level = SOL_SOCKET, h->cmsg_type = SCM_RIGHTS, h->cmsg_len = CMSG_LEN(sizeof(int));
  memcpy(CMSG_DATA(h), &pipes[1], sizeof(int));
  CHECK(sendmsg(pair[0], &m, 0) == 1);
  memset(control, 0, sizeof control);
  part = (struct iovec){b, 1};
  m = (struct msghdr){.msg_iov = &part, .msg_iovlen = 1, .msg_control = control, .msg_controllen = sizeof control};
  CHECK(recvmsg(pair[1], &m, 0) == 1 && (h = CMSG_FIRSTHDR(&m)) && h->cmsg_level == SOL_SOCKET && h->cmsg_type == SCM_RIGHTS && !CMSG_NXTHDR(&m, h));
  int passed;
  memcpy(&passed, CMSG_DATA(h), sizeof passed);
  CHECK(write(passed, "y", 1) == 1 && read(pipes[0], b, 1) == 1 && b[0] == 'y');
  // A memory file keeps its seals when the descriptor is passed and the one that made it is closed
  extern int memfd_create(const char*, unsigned);
  int made = memfd_create("pass", 1 | 2);
  CHECK(made >= 0 && ftruncate(made, 4096) == 0 && fcntl(made, 1033, 2 | 4) == 0);
  memset(control, 0, sizeof control);
  part = (struct iovec){"x", 1};
  m = (struct msghdr){.msg_iov = &part, .msg_iovlen = 1, .msg_control = control, .msg_controllen = sizeof control};
  h = CMSG_FIRSTHDR(&m);
  h->cmsg_level = SOL_SOCKET, h->cmsg_type = SCM_RIGHTS, h->cmsg_len = CMSG_LEN(sizeof(int));
  memcpy(CMSG_DATA(h), &made, sizeof(int));
  CHECK(sendmsg(pair[0], &m, 0) == 1 && close(made) == 0);
  memset(control, 0, sizeof control);
  part = (struct iovec){b, 1};
  m = (struct msghdr){.msg_iov = &part, .msg_iovlen = 1, .msg_control = control, .msg_controllen = sizeof control};
  CHECK(recvmsg(pair[1], &m, 0) == 1 && (h = CMSG_FIRSTHDR(&m)) && h->cmsg_type == SCM_RIGHTS);
  memcpy(&passed, CMSG_DATA(h), sizeof passed);
  CHECK((fcntl(passed, 1034) & (2 | 4)) == (2 | 4));
  char* shared = mmap(0, 4096, PROT_READ | PROT_WRITE, MAP_SHARED, passed, 0);
  CHECK(shared != MAP_FAILED && munmap(shared, 4096) == 0 && close(passed) == 0);
  struct ucred who;
  socklen_t size = sizeof who;
  CHECK(getsockopt(pair[0], SOL_SOCKET, SO_PEERCRED, &who, &size) == 0 && who.uid == getuid() && who.pid == getpid());

  // Chromium's crash socket is a Unix SOCK_SEQPACKET pair that asks for the sender's credentials
  int seq[2], kind = 0, on = 1;
  socklen_t kind_n = sizeof kind;
  CHECK(socketpair(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0, seq) == 0);
  CHECK(getsockopt(seq[0], SOL_SOCKET, SO_TYPE, &kind, &kind_n) == 0 && kind == SOCK_SEQPACKET);
  CHECK(setsockopt(seq[1], SOL_SOCKET, SO_PASSCRED, &on, sizeof on) == 0);
  CHECK(send(seq[0], "abcd", 4, 0) == 4 && send(seq[0], "ef", 2, 0) == 2);
  CHECK(recv(seq[1], b, sizeof b, 0) == 4 && !memcmp(b, "abcd", 4));
  CHECK(recv(seq[1], b, sizeof b, 0) == 2 && !memcmp(b, "ef", 2));
  char cred[CMSG_SPACE(sizeof(struct ucred))] = {0};
  part = (struct iovec){b, sizeof b};
  CHECK(send(seq[0], "z", 1, 0) == 1);
  m = (struct msghdr){.msg_iov = &part, .msg_iovlen = 1, .msg_control = cred, .msg_controllen = sizeof cred};
  CHECK(recvmsg(seq[1], &m, 0) == 1 && (h = CMSG_FIRSTHDR(&m)) && h->cmsg_level == SOL_SOCKET && h->cmsg_type == SCM_CREDENTIALS);
  memcpy(&who, CMSG_DATA(h), sizeof who);
  CHECK(who.pid == getpid() && who.uid == getuid());
  int again = dup(seq[0]);
  kind_n = sizeof kind;
  CHECK(again >= 0 && getsockopt(again, SOL_SOCKET, SO_TYPE, &kind, &kind_n) == 0 && kind == SOCK_SEQPACKET);
  close(again), close(seq[0]), close(seq[1]);

  struct ifaddrs* all;
  CHECK(getifaddrs(&all) == 0);
  int loopback = 0;
  for (struct ifaddrs* i = all; i; i = i->ifa_next)
    if (i->ifa_addr->sa_family == AF_INET && (i->ifa_flags & IFF_LOOPBACK)) loopback = 1;
  freeifaddrs(all);
  CHECK(loopback);

  // epoll with an event counter and a timer
  errno = 0;
  CHECK(eventfd(0, ~0) == -1 && errno == EINVAL);
  int ep = epoll_create1(EPOLL_CLOEXEC), ev = eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC), timer = timerfd_create(CLOCK_MONOTONIC, TFD_NONBLOCK);
  CHECK(ep >= 0 && ev >= 0 && timer >= 0);
  struct epoll_event event = {EPOLLIN, {.fd = ev}}, out[4];
  CHECK(epoll_ctl(ep, EPOLL_CTL_ADD, ev, &event) == 0);
  event.data.fd = timer;
  CHECK(epoll_ctl(ep, EPOLL_CTL_ADD, timer, &event) == 0 && epoll_wait(ep, out, 4, 0) == 0);
  uint64_t v = 0;
  CHECK(read(ev, &v, 8) == -1 && errno == EAGAIN);
  CHECK(eventfd_write(ev, 3) == 0 && eventfd_write(ev, 4) == 0 && epoll_wait(ep, out, 4, 1000) == 1 && out[0].data.fd == ev);
  CHECK(read(ev, &v, 8) == 8 && v == 7 && epoll_wait(ep, out, 4, 0) == 0);
  pthread_t t;
  pthread_create(&t, 0, later, (void*)(long)ev);
  CHECK(epoll_wait(ep, out, 4, 2000) == 1 && eventfd_read(ev, &v) == 0 && v == 1);
  pthread_join(t, 0);
  struct itimerspec when = {{0, 10000000}, {0, 30000000}}, now;
  CHECK(timerfd_settime(timer, 0, &when, 0) == 0 && timerfd_gettime(timer, &now) == 0 && now.it_interval.tv_nsec == 10000000 && now.it_value.tv_nsec > 0);
  CHECK(epoll_wait(ep, out, 4, 2000) == 1 && out[0].data.fd == timer && read(timer, &v, 8) == 8 && v >= 1);
  usleep(35000);
  CHECK(read(timer, &v, 8) == 8 && v >= 2);
  when = (struct itimerspec){0};
  CHECK(timerfd_settime(timer, 0, &when, 0) == 0 && epoll_wait(ep, out, 4, 30) == 0);
  int sem = eventfd(2, EFD_SEMAPHORE);
  CHECK(read(sem, &v, 8) == 8 && v == 1 && read(sem, &v, 8) == 8 && v == 1);
  pthread_create(&t, 0, later, (void*)(long)sem);
  CHECK(read(sem, &v, 8) == 8 && v == 1);
  pthread_join(t, 0);
  close(sem), close(ev), close(timer), close(ep);
  fd_set set;
  FD_ZERO(&set);
  FD_SET(pipes[0], &set);
  struct timeval none = {0, 1000};
  CHECK(select(pipes[0] + 1, &set, 0, 0, &none) == 0);
  close(pipes[0]), close(pipes[1]), close(passed), close(pair[0]), close(pair[1]);
  return 0;
}
