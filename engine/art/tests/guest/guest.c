// The native half of Main, as an app's library
#include <jni.h>
#include <pthread.h>
#include <setjmp.h>
#include <signal.h>
#include <stdarg.h>
#include <stdio.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/prctl.h>
#include <unistd.h>

static JavaVM* vm;

#define ARGUMENTS jboolean z, jbyte b, jchar c, jshort s, jint i, jlong j, jfloat f, jdouble d, jstring t, jint k, jbyte l, jdouble m
#define PASSED z, b, c, s, i, j, f, d, t, k, l, m

// the text that Java makes of the same values, by way of a variadic call with all of them
static jstring all(JNIEnv* env, ARGUMENTS) {
  jclass main = (*env)->FindClass(env, "Main");
  jmethodID id = (*env)->GetStaticMethodID(env, main, "all", "(ZBCSIJFDLjava/lang/String;IBD)Ljava/lang/String;");
  return (*env)->CallStaticObjectMethod(env, main, id, PASSED);
}

JNIEXPORT jstring JNICALL Java_Main_named(JNIEnv* env, jclass c_, ARGUMENTS) { return all(env, PASSED); }
JNIEXPORT jstring JNICALL Java_Main_namedOnThis(JNIEnv* env, jobject this_, ARGUMENTS) { return all(env, PASSED); }
static jstring reg(JNIEnv* env, jclass c_, ARGUMENTS) { return all(env, PASSED); }
static jstring reg_this(JNIEnv* env, jobject this_, ARGUMENTS) { return all(env, PASSED); }
static jstring fast(JNIEnv* env, jclass c_, ARGUMENTS) { return all(env, PASSED); }

static jdouble critical(jint a, jint b, jint c, jint d, jint e, jint f, jint g, jint h, jint i, jbyte j, jfloat k, jshort l, jlong m, jdouble n,
                        jfloat o, jdouble p, jfloat q, jdouble r, jfloat s, jdouble t, jfloat u, jdouble v, jfloat w, jchar x, jdouble y, jint z) {
  double values[] = {a, b, c, d, e, f, g, h, i, j, k, l, m, n, o, p, q, r, s, t, u, v, w, x, y, z}, sum = 0;
  for (int n_ = 0; n_ < 26; n_++) sum += (n_ + 1) * values[n_];
  return sum;
}

JNIEXPORT jfloat JNICALL Java_Main_floats(JNIEnv* env, jclass c_, jfloat a, jfloat b, jfloat c, jfloat d, jfloat e, jfloat f, jfloat g, jfloat h,
                                          jfloat i, jbyte j, jfloat k, jshort l, jfloat m) {
  float values[] = {a, b, c, d, e, f, g, h, i, j, k, l, m}, sum = 0;
  for (int n = 0; n < 13; n++) sum += (n + 1) * values[n];
  return sum;
}

JNIEXPORT jboolean JNICALL Java_Main_yes(JNIEnv* env, jclass c, jboolean z) { return z; }
JNIEXPORT jbyte JNICALL Java_Main_aByte(JNIEnv* env, jclass c) { return -3; }
JNIEXPORT jchar JNICALL Java_Main_aChar(JNIEnv* env, jclass c) { return 0xfffe; }
JNIEXPORT jshort JNICALL Java_Main_aShort(JNIEnv* env, jclass c) { return -4; }

// ---- all the ways of calling Java

#define VALUES (jboolean)1, (jbyte)-2, (jchar)0xe9, (jshort)-300, 123456789, -1234567890123LL, 1.5f, -2.25, text, -7, (jbyte)100, 1e100
#define SIGNATURE "(ZBCSIJFDLjava/lang/String;IBD)"

#define TYPES(X) X(Object, jobject) X(Boolean, jboolean) X(Byte, jbyte) X(Char, jchar) X(Short, jshort) X(Int, jint) X(Long, jlong) X(Float, jfloat) X(Double, jdouble)

#define BY_LIST(Type, type)                                                                 \
  static type list##Type(JNIEnv* env, int way, jobject o, jclass c, jmethodID m, ...) {     \
    va_list list;                                                                           \
    va_start(list, m);                                                                      \
    type r = way == 0 ? (*env)->Call##Type##MethodV(env, o, m, list)                        \
             : way == 1 ? (*env)->CallNonvirtual##Type##MethodV(env, o, c, m, list)         \
                        : (*env)->CallStatic##Type##MethodV(env, c, m, list);               \
    va_end(list);                                                                           \
    return r;                                                                               \
  }
TYPES(BY_LIST)

static void list_void(JNIEnv* env, int way, jobject o, jclass c, jmethodID m, ...) {
  va_list list;
  va_start(list, m);
  if (way == 0) (*env)->CallVoidMethodV(env, o, m, list);
  else if (way == 1) (*env)->CallNonvirtualVoidMethodV(env, o, c, m, list);
  else (*env)->CallStaticVoidMethodV(env, c, m, list);
  va_end(list);
}

static jobject new_list(JNIEnv* env, jclass c, jmethodID m, ...) {
  va_list list;
  va_start(list, m);
  jobject o = (*env)->NewObjectV(env, c, m, list);
  va_end(list);
  return o;
}

static jint calls(JNIEnv* env, jobject this_, jobject base) {
  jstring text = (*env)->NewStringUTF(env, "text");
  jclass main = (*env)->FindClass(env, "Main"), own = (*env)->GetObjectClass(env, base);
  jclass calls = (*env)->FindClass(env, "Calls");
  jobject it = (*env)->NewObject(env, calls, (*env)->GetMethodID(env, calls, "<init>", "()V"));
  int good = 0;
  jfieldID seen = (*env)->GetStaticFieldID(env, main, "seen", "Ljava/lang/String;");
  jfieldID expected_field = (*env)->GetStaticFieldID(env, main, "EXPECTED", "Ljava/lang/String;");
  const char* expected = (*env)->GetStringUTFChars(env, (*env)->GetStaticObjectField(env, main, expected_field), 0);
  jint hash = 0;
  for (const char* p = expected; *p;) {
    unsigned c = (unsigned char)*p++;
    if (c >= 0xc0) c = (c & 0x1f) << 6 | (*p++ & 0x3f);
    hash = hash * 31 + c;
  }
#define CHECKED(Type, type, letter, value)                                                                         \
  {                                                                                                                \
    jmethodID v = (*env)->GetMethodID(env, calls, "v" #letter, SIGNATURE #letter);                                 \
    jmethodID s = (*env)->GetStaticMethodID(env, calls, "s" #letter, SIGNATURE #letter);                           \
    good += (*env)->Call##Type##Method(env, it, v, VALUES) == value;                                               \
    good += (*env)->CallNonvirtual##Type##Method(env, it, calls, v, VALUES) == value;                              \
    good += (*env)->CallStatic##Type##Method(env, calls, s, VALUES) == value;                                      \
    good += list##Type(env, 0, it, calls, v, VALUES) == value;                                                     \
    good += list##Type(env, 1, it, calls, v, VALUES) == value;                                                     \
    good += list##Type(env, 2, it, calls, s, VALUES) == value;                                                     \
  }
  CHECKED(Boolean, jboolean, Z, 1)
  CHECKED(Byte, jbyte, B, -100)
  CHECKED(Char, jchar, C, 0xfffd)
  CHECKED(Short, jshort, S, -30000)
  CHECKED(Int, jint, I, 123456789 - 7)
  CHECKED(Long, jlong, J, -1234567890123LL * 3)
  CHECKED(Float, jfloat, F, 1.5f * 100)
  CHECKED(Double, jdouble, D, 1e100 - 2.25)
  {
    jmethodID v = (*env)->GetMethodID(env, calls, "vL", SIGNATURE "Ljava/lang/String;");
    jmethodID s = (*env)->GetStaticMethodID(env, calls, "sL", SIGNATURE "Ljava/lang/String;");
    jobject got[] = {(*env)->CallObjectMethod(env, it, v, VALUES), (*env)->CallNonvirtualObjectMethod(env, it, calls, v, VALUES),
                     (*env)->CallStaticObjectMethod(env, calls, s, VALUES), listObject(env, 0, it, calls, v, VALUES),
                     listObject(env, 1, it, calls, v, VALUES), listObject(env, 2, it, calls, s, VALUES)};
    for (int n = 0; n < 6; n++) {
      const char* u = (*env)->GetStringUTFChars(env, got[n], 0);
      good += !strcmp(u, expected);
      (*env)->ReleaseStringUTFChars(env, got[n], u);
    }
  }
  {
    jmethodID note = (*env)->GetStaticMethodID(env, main, "note", SIGNATURE "V");
    jmethodID v = (*env)->GetMethodID(env, calls, "vV", SIGNATURE "V");
    for (int way = 0; way < 6; way++) {
      (*env)->SetStaticObjectField(env, main, seen, NULL);
      if (way == 0) (*env)->CallVoidMethod(env, it, v, VALUES);
      if (way == 1) (*env)->CallNonvirtualVoidMethod(env, it, calls, v, VALUES);
      if (way == 2) (*env)->CallStaticVoidMethod(env, main, note, VALUES);
      if (way == 3) list_void(env, 0, it, calls, v, VALUES);
      if (way == 4) list_void(env, 1, it, calls, v, VALUES);
      if (way == 5) list_void(env, 2, it, main, note, VALUES);
      jstring now = (*env)->GetStaticObjectField(env, main, seen);
      if (now) {
        const char* u = (*env)->GetStringUTFChars(env, now, 0);
        good += !strcmp(u, expected);
      }
    }
  }
  jmethodID make = (*env)->GetMethodID(env, main, "<init>", SIGNATURE "V");
  jfieldID base_field = (*env)->GetFieldID(env, main, "base", "I");
  good += (*env)->GetIntField(env, (*env)->NewObject(env, main, make, VALUES), base_field) == hash;
  good += (*env)->GetIntField(env, new_list(env, main, make, VALUES), base_field) == hash;
  // a method that a class of its own overrides
  jmethodID vz = (*env)->GetMethodID(env, (*env)->FindClass(env, "Main$Base"), "vz", "(ID)Z");
  if (!(*env)->CallBooleanMethod(env, base, vz, 1, 2.0) || (*env)->CallNonvirtualBooleanMethod(env, base, (*env)->FindClass(env, "Main$Base"), vz, 1, 2.0)) return -1;
  return good;
}

static jstring narrow_fields(JNIEnv* env, jclass main) {
  jmethodID make = (*env)->GetMethodID(env, main, "<init>", "()V");
  jobject it = (*env)->NewObject(env, main, make);
  // dirty upper bits, as a register may have
  volatile int big = 0x7fff0001;
  (*env)->SetStaticBooleanField(env, main, (*env)->GetStaticFieldID(env, main, "sz", "Z"), (jboolean)big);
  (*env)->SetStaticByteField(env, main, (*env)->GetStaticFieldID(env, main, "sb", "B"), (jbyte)(big + 250));
  (*env)->SetStaticCharField(env, main, (*env)->GetStaticFieldID(env, main, "sc", "C"), (jchar)(big + 64999));
  (*env)->SetStaticShortField(env, main, (*env)->GetStaticFieldID(env, main, "ss", "S"), (jshort)(big + 65529));
  (*env)->SetBooleanField(env, it, (*env)->GetFieldID(env, main, "iz", "Z"), (jboolean)big);
  (*env)->SetByteField(env, it, (*env)->GetFieldID(env, main, "ib", "B"), (jbyte)(big + 250));
  (*env)->SetCharField(env, it, (*env)->GetFieldID(env, main, "ic", "C"), (jchar)(big + 64999));
  (*env)->SetShortField(env, it, (*env)->GetFieldID(env, main, "is", "S"), (jshort)(big + 65529));
  char out[96];
  snprintf(out, sizeof out, "%s %d %d %d %s %d %d %d", (*env)->GetStaticBooleanField(env, main, (*env)->GetStaticFieldID(env, main, "sz", "Z")) ? "true" : "false",
           (*env)->GetStaticByteField(env, main, (*env)->GetStaticFieldID(env, main, "sb", "B")),
           (*env)->GetStaticCharField(env, main, (*env)->GetStaticFieldID(env, main, "sc", "C")),
           (*env)->GetStaticShortField(env, main, (*env)->GetStaticFieldID(env, main, "ss", "S")),
           (*env)->GetBooleanField(env, it, (*env)->GetFieldID(env, main, "iz", "Z")) ? "true" : "false",
           (*env)->GetByteField(env, it, (*env)->GetFieldID(env, main, "ib", "B")), (*env)->GetCharField(env, it, (*env)->GetFieldID(env, main, "ic", "C")),
           (*env)->GetShortField(env, it, (*env)->GetFieldID(env, main, "is", "S")));
  return (*env)->NewStringUTF(env, out);
}

static jstring thrown(JNIEnv* env, jclass main) {
  (*env)->CallStaticVoidMethod(env, main, (*env)->GetStaticMethodID(env, main, "throwing", "(I)V"), 7);
  jthrowable e = (*env)->ExceptionOccurred(env);
  if (!e) return (*env)->NewStringUTF(env, "nothing");
  (*env)->ExceptionClear(env);
  jmethodID text = (*env)->GetMethodID(env, (*env)->GetObjectClass(env, e), "toString", "()Ljava/lang/String;");
  return (*env)->CallObjectMethod(env, e, text);
}

static void throw_new(JNIEnv* env, jclass main, jstring text) {
  const char* t = (*env)->GetStringUTFChars(env, text, 0);
  (*env)->ThrowNew(env, (*env)->FindClass(env, "java/lang/IllegalArgumentException"), t);
  (*env)->ReleaseStringUTFChars(env, text, t);
}

static jclass main_class;

static void* attached(void* result) {
  JNIEnv* env;
  if ((*vm)->GetEnv(vm, (void**)&env, JNI_VERSION_1_6) != JNI_EDETACHED) return 0;
  JavaVMAttachArgs args = {JNI_VERSION_1_6, "from-the-library", 0};
  if ((*vm)->AttachCurrentThread(vm, &env, &args) != JNI_OK) return 0;
  jmethodID on = (*env)->GetStaticMethodID(env, main_class, "onThread", "(ILjava/lang/String;)V");
  jstring name = (*env)->NewStringUTF(env, "from-the-library");
  for (int i = 0; i < 999; i++) (*env)->CallStaticVoidMethod(env, main_class, on, 2, name);
  (*env)->CallStaticVoidMethod(env, main_class, on, 2, name);
  int ok = !(*env)->ExceptionCheck(env) && (*vm)->GetEnv(vm, (void**)&env, JNI_VERSION_1_6) == JNI_OK;
  (*vm)->DetachCurrentThread(vm);
  return ok ? result : 0;
}

static jboolean own_thread(JNIEnv* env, jclass main) {
  main_class = (*env)->NewGlobalRef(env, main);
  JavaVM* same;
  JNIEnv* here;
  if ((*env)->GetJavaVM(env, &same) || same != vm || (*vm)->GetEnv(vm, (void**)&here, JNI_VERSION_1_6) || here != env) return 0;
  pthread_t t;
  void* r;
  pthread_create(&t, 0, attached, (void*)1);
  pthread_join(t, &r);
  return r == (void*)1;
}

static sigjmp_buf out;
static void handler(int s, siginfo_t* info, void* context) { siglongjmp(out, 1); }

// the library's own handler for its own faults, beside the runtime's
static jint guest_fault(JNIEnv* env, jclass main) {
  struct sigaction a = {.sa_sigaction = handler, .sa_flags = SA_SIGINFO}, old, old_bus;
  sigaction(SIGSEGV, &a, &old);
  volatile char* page = mmap(0, 16384, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
  int caught = 0;
  if (sigsetjmp(out, 1) == 0) *page = 1;
  else caught = 1;
  // a fault in Java while this handler is there still is the runtime's
  (*env)->CallStaticVoidMethod(env, main, (*env)->GetStaticMethodID(env, main, "faults", "()V"));
  if ((*env)->ExceptionCheck(env)) caught = 100;
  if (sigsetjmp(out, 1) == 0) *page = 1;
  else caught++;
  sigaction(SIGSEGV, &old, 0);
  munmap((void*)page, 16384);
  return caught == 2 ? 42 : caught;
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* java, void* reserved) {
  vm = java;
  JNIEnv* env;
  if ((*vm)->GetEnv(vm, (void**)&env, JNI_VERSION_1_6)) return JNI_ERR;
  static const JNINativeMethod methods[] = {
      {"registered", SIGNATURE "Ljava/lang/String;", (void*)reg},
      {"registeredOnThis", SIGNATURE "Ljava/lang/String;", (void*)reg_this},
      {"fast", SIGNATURE "Ljava/lang/String;", (void*)fast},
      {"critical", "(IIIIIIIIIBFSJDFDFDFDFDFCDI)D", (void*)critical},
      {"calls", "(LMain$Base;)I", (void*)calls},
      {"narrowFields", "()Ljava/lang/String;", (void*)narrow_fields},
      {"thrown", "()Ljava/lang/String;", (void*)thrown},
      {"throwNew", "(Ljava/lang/String;)V", (void*)throw_new},
      {"ownThread", "()Z", (void*)own_thread},
      {"guestFault", "()I", (void*)guest_fault},
  };
  jclass main = (*env)->FindClass(env, "Main");
  if ((*env)->RegisterNatives(env, main, methods, sizeof methods / sizeof *methods)) return JNI_ERR;
  return JNI_VERSION_1_6;
}
