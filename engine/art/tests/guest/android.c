// What the library asks of Android's own libraries
#include <android/configuration.h>
#include <android/looper.h>
#include <android/trace.h>
#include <jni.h>
#include <stdint.h>
#include <sys/eventfd.h>
#include <unistd.h>

static int called;
static int on_data(int fd, int events, void* data) {
  char buffer[8];
  if (read(fd, buffer, sizeof buffer) > 0) called += (intptr_t)data;
  return 1;
}

JNIEXPORT jint JNICALL Java_Main_android(JNIEnv* env, jclass c) {
  ALooper* looper = ALooper_prepare(ALOOPER_PREPARE_ALLOW_NON_CALLBACKS);
  if (!looper || looper != ALooper_forThread()) return 1;
  int pipes[2];
  if (pipe(pipes) || ALooper_addFd(looper, pipes[0], ALOOPER_POLL_CALLBACK, ALOOPER_EVENT_INPUT, on_data, (void*)5) != 1) return 2;
  if (write(pipes[1], "x", 1) != 1 || ALooper_pollOnce(1000, 0, 0, 0) != ALOOPER_POLL_CALLBACK || called != 5) return 3;
  int event = eventfd(0, EFD_NONBLOCK);
  uint64_t one = 1;
  if (ALooper_addFd(looper, event, 7, ALOOPER_EVENT_INPUT, 0, 0) != 1) return 4;
  if (write(event, &one, sizeof one) != sizeof one || ALooper_pollOnce(1000, 0, 0, 0) != 7) return 5;
  ALooper_wake(looper);
  ALooper_removeFd(looper, event);
  if (ALooper_pollOnce(1000, 0, 0, 0) != ALOOPER_POLL_WAKE) return 6;
  AConfiguration* configuration = AConfiguration_new();
  if (!configuration) return 7;
  AConfiguration_delete(configuration);
  ATrace_beginSection("section");
  ATrace_endSection();
  return 0;
}
