// Lets static Java methods answer for native methods of Android's own classes. apksim leaves most of the media classes'
// native half out, or has it for sound only. Each native method gets a small function of its own from libffi, which calls the
// Java method with the same name and arguments. If that calls Natives.pass(), apksim's own function answers instead.
#include <dlfcn.h>
#include <ffi/ffi.h>
#include <jni.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "video.h"

enum { MOST = 16 };
struct answer {
    ffi_cif cif;
    ffi_type *types[MOST];
    char kinds[MOST + 1], result;   // as in a signature, with L for every object
    int isStatic;
    jclass by;
    jmethodID mine;
    void (*theirs)(void);
};
static _Thread_local int passed;

static ffi_type *typeOf(char kind) {
    switch (kind) {
    case 'V': return &ffi_type_void;
    case 'Z': return &ffi_type_uint8;
    case 'B': return &ffi_type_sint8;
    case 'C': return &ffi_type_uint16;
    case 'S': return &ffi_type_sint16;
    case 'I': return &ffi_type_sint32;
    case 'J': return &ffi_type_sint64;
    case 'F': return &ffi_type_float;
    case 'D': return &ffi_type_double;
    default: return &ffi_type_pointer;
    }
}

static void answer(ffi_cif *cif, void *result, void **args, void *data) {
    struct answer *a = data;
    JNIEnv *env = *(JNIEnv **)args[0];
    jvalue values[MOST];
    int n = 0;
    for (int i = a->isStatic ? 2 : 1; i < (int)cif->nargs; i++) {
        switch (a->kinds[i]) {
        case 'Z': values[n++].z = *(jboolean *)args[i]; break;
        case 'I': values[n++].i = *(jint *)args[i]; break;
        case 'J': values[n++].j = *(jlong *)args[i]; break;
        case 'F': values[n++].f = *(jfloat *)args[i]; break;
        default: values[n++].l = *(jobject *)args[i];
        }
    }
    int before = passed;    // an answer can lead to another one on the same thread
    passed = 0;
    switch (a->result) {
    case 'V': (*env)->CallStaticVoidMethodA(env, a->by, a->mine, values); break;
    case 'Z': *(ffi_arg *)result = (*env)->CallStaticBooleanMethodA(env, a->by, a->mine, values); break;
    case 'I': *(ffi_sarg *)result = (*env)->CallStaticIntMethodA(env, a->by, a->mine, values); break;
    case 'J': *(jlong *)result = (*env)->CallStaticLongMethodA(env, a->by, a->mine, values); break;
    default: *(jobject *)result = (*env)->CallStaticObjectMethodA(env, a->by, a->mine, values);
    }
    int pass = passed;
    passed = before;
    if (pass && a->theirs && !(*env)->ExceptionCheck(env)) ffi_call(cif, a->theirs, result, args);
}

static void pass(JNIEnv *env, jclass c) { passed = 1; }

/** `at` is where ART keeps the native method: 16 bytes of numbers, and then its function. */
static jboolean install(JNIEnv *env, jclass c, jclass of, jstring name, jstring signature, jboolean isStatic, jlong at, jobject by) {
    struct answer *a = calloc(1, sizeof *a);
    const char *n = (*env)->GetStringUTFChars(env, name, NULL), *s = (*env)->GetStringUTFChars(env, signature, NULL), *p = s + 1;
    int count = 2, ok = 0;
    a->types[0] = a->types[1] = &ffi_type_pointer;
    a->isStatic = isStatic;
    for (; *p != ')' && count < MOST; p++, count++) {
        a->kinds[count] = *p == '[' ? 'L' : *p;
        a->types[count] = typeOf(a->kinds[count]);
        while (*p == '[') p++;
        if (*p == 'L') p = strchr(p, ';');
    }
    a->result = p[1] == '[' ? 'L' : p[1];
    Dl_info info;
    void *now = ((void **)at)[2], *code;
    if (now && dladdr(now, &info) && strstr(info.dli_fname, "libandroid_runtime")) a->theirs = (void (*)(void))now;
    a->mine = (*env)->FromReflectedMethod(env, by);
    a->by = (*env)->NewGlobalRef(env, (*env)->GetObjectClass(env, by)); // only until the next line
    jmethodID owner = (*env)->GetMethodID(env, a->by, "getDeclaringClass", "()Ljava/lang/Class;");
    jclass class = (*env)->CallObjectMethod(env, by, owner);
    (*env)->DeleteGlobalRef(env, a->by);
    a->by = (*env)->NewGlobalRef(env, class);
    ffi_closure *closure = ffi_closure_alloc(sizeof *closure, &code);
    if (*p == ')' && closure && ffi_prep_cif(&a->cif, FFI_DEFAULT_ABI, count, typeOf(a->result), a->types) == FFI_OK
        && ffi_prep_closure_loc(closure, &a->cif, answer, a, code) == FFI_OK) {
        JNINativeMethod method = {n, s, code};
        ok = !(*env)->RegisterNatives(env, of, &method, 1);
    }
    (*env)->ReleaseStringUTFChars(env, name, n);
    (*env)->ReleaseStringUTFChars(env, signature, s);
    return ok;
}

// Watches a method of an app: Watch.before() is called ahead of it, and Watch.after() with what it returned. Without a debug agent,
// which would make all of the app's code slower. ART's own record of the method is copied, and the copy runs the method's code. The
// record itself becomes that of a native method, with a function from libffi.
struct watched {
    ffi_cif cif;
    ffi_type *types[MOST];
    char kinds[MOST + 1];
    int id;
    jclass of;
    struct method { uint32_t class, flags, index, more; void *data, *entry; } original;  // ART's, 32 bytes
};
static jclass watch;
static jmethodID before, after;

static void watching(ffi_cif *cif, void *result, void **args, void *data) {
    struct watched *w = data;
    JNIEnv *env = *(JNIEnv **)args[0];
    jobject on = *(jobject *)args[1], back = NULL;
    int count = cif->nargs - 2;
    jvalue values[MOST] = {0};
    jlong numbers[MOST] = {0};
    if ((*env)->PushLocalFrame(env, MOST + 8)) return;
    jlongArray plain = (*env)->NewLongArray(env, count);
    jobjectArray objects = plain ? (*env)->NewObjectArray(env, count, (*env)->FindClass(env, "java/lang/Object"), NULL) : NULL;
    for (int i = 0; objects && i < count; i++) {
        void *arg = args[i + 2];
        switch (w->kinds[i]) {
        case 'Z': numbers[i] = values[i].z = *(jboolean *)arg; break;
        case 'B': numbers[i] = values[i].b = *(jbyte *)arg; break;
        case 'C': numbers[i] = values[i].c = *(jchar *)arg; break;
        case 'S': numbers[i] = values[i].s = *(jshort *)arg; break;
        case 'I': numbers[i] = values[i].i = *(jint *)arg; break;
        case 'J': numbers[i] = values[i].j = *(jlong *)arg; break;
        case 'F': values[i].f = *(jfloat *)arg; numbers[i] = values[i].i; break;
        case 'D': values[i].d = *(jdouble *)arg; numbers[i] = values[i].j; break;
        default: (*env)->SetObjectArrayElement(env, objects, i, values[i].l = *(jobject *)arg);
        }
    }
    if (objects) {
        (*env)->SetLongArrayRegion(env, plain, 0, count, numbers);
        (*env)->CallStaticVoidMethod(env, watch, before, w->id, on, plain, objects);
    }
    if (!(*env)->ExceptionCheck(env)) {
        // The garbage collector moves classes. It knows the copy only while that runs, so the copy gets the class's place each time.
        // A fresh local reference has it: ART keeps those correct.
        w->original.class = *(uint32_t *)((uintptr_t)(*env)->NewLocalRef(env, w->of) & ~(uintptr_t)3);
        jmethodID method = (jmethodID)&w->original;     // ART takes the record's address for the method, as its numbers are odd
        if (cif->rtype == &ffi_type_void) (*env)->CallNonvirtualVoidMethodA(env, on, w->of, method, values);
        else back = (*env)->CallNonvirtualObjectMethodA(env, on, w->of, method, values);
    }
    if (!(*env)->ExceptionCheck(env)) back = (*env)->CallStaticObjectMethod(env, watch, after, w->id, back);
    back = (*env)->PopLocalFrame(env, (*env)->ExceptionCheck(env) ? NULL : back);
    if (cif->rtype != &ffi_type_void) *(jobject *)result = back;
}

/**
 * Code that ART compiled earlier can have the method inside it, and would go past the watch. ART drops all compiled code when an app
 * becomes debuggable, and makes it anew when needed. Where it is kept is only known from that function's own instructions.
 */
static void dropCompiled(void) {
    enum { COMPILER = 0xF9400268, IT = 0xF9400100,      // ldr x8, [x19, #…], x19 being the runtime, and ldr x0, [x8, #…]
           OFFSET = 0xFFF << 10, IF_NONE = 0xB4000008 };    // cbz x8
    char **runtime = dlsym(RTLD_DEFAULT, "_ZN3art7Runtime9instance_E");
    const uint32_t *code = dlsym(RTLD_DEFAULT, "_ZN3art7Runtime19DeoptimizeBootImageEv");
    void (*drop)(void *) = dlsym(RTLD_DEFAULT, "_ZN3art3jit12JitCodeCache25InvalidateAllCompiledCodeEv");
    for (int i = 0; runtime && *runtime && code && drop && i < 40; i++) {
        if ((code[i] & ~OFFSET) != COMPILER || (code[i + 1] & 0xFF00001F) != IF_NONE || (code[i + 2] & ~OFFSET) != IT) continue;
        char *compiler = *(char **)(*runtime + ((code[i] & OFFSET) >> 10) * 8);
        if (compiler) drop(*(void **)(compiler + ((code[i + 2] & OFFSET) >> 10) * 8));
        return;
    }
    fprintf(stderr, "apkbox bridge: some calls of a watched method may not be seen\n");
}

/** On the main thread, so that the method is not running there. `code` and `native` are methods that nobody ever called: their functions are ART's own ways in. */
static jboolean watchMethod(JNIEnv *env, jclass c, jclass of, jstring kinds, jint id, jlong at, jlong code, jlong native) {
    enum { NATIVE = 0x100, NO_COMPILER = 0x2000000,
           // What ART notes about a method with code. For a native one, some of these bits mean other things.
           ABOUT_CODE = 0x80000 | 0x100000 | 0x200000 | 0x40000000 };
    void (*stop)(void *, const char *, _Bool) = dlsym(RTLD_DEFAULT, "_ZN3art16ScopedSuspendAllC1EPKcb");
    void (*go)(void *) = dlsym(RTLD_DEFAULT, "_ZN3art16ScopedSuspendAllD1Ev");
    struct method *method = (struct method *)at;
    struct watched *w = calloc(1, sizeof *w);
    int count = (*env)->GetStringUTFLength(env, kinds) - 1;     // the last one is what it returns
    void *function;
    ffi_closure *closure = ffi_closure_alloc(sizeof *closure, &function);
    if (!stop || !go || !closure || count + 2 > MOST) return JNI_FALSE;
    (*env)->GetStringUTFRegion(env, kinds, 0, count + 1, w->kinds);
    w->types[0] = w->types[1] = &ffi_type_pointer;
    for (int i = 0; i < count; i++) w->types[i + 2] = typeOf(w->kinds[i]);
    w->id = id;
    w->of = (*env)->NewGlobalRef(env, of);
    if (!watch) {
        before = (*env)->GetStaticMethodID(env, c, "before", "(ILjava/lang/Object;[J[Ljava/lang/Object;)V");
        after = (*env)->GetStaticMethodID(env, c, "after", "(ILjava/lang/Object;)Ljava/lang/Object;");
        watch = (*env)->NewGlobalRef(env, c);
    }
    if (ffi_prep_cif(&w->cif, FFI_DEFAULT_ABI, count + 2, typeOf(w->kinds[count]), w->types) != FFI_OK
        || ffi_prep_closure_loc(closure, &w->cif, watching, w, function) != FFI_OK) return JNI_FALSE;
    char all[16];
    stop(all, "apkbox", 0);
    w->original = *method;
    w->original.flags |= NO_COMPILER;
    w->original.entry = ((struct method *)code)->entry;
    method->flags = (method->flags & ~ABOUT_CODE) | NATIVE;
    method->data = function;
    method->entry = ((struct method *)native)->entry;
    dropCompiled();
    go(all);
    return JNI_TRUE;
}

int registerWatch(JNIEnv *env, jclass class) {
    static const JNINativeMethod method = {"watch", "(Ljava/lang/Class;Ljava/lang/String;IJJJ)Z", watchMethod};
    return (*env)->RegisterNatives(env, class, &method, 1);
}

int registerNatives(JNIEnv *env, jclass class) {
    static const JNINativeMethod methods[] = {
        {"pass", "()V", pass}, {"install", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;ZJLjava/lang/reflect/Method;)Z", install},
    };
    return (*env)->RegisterNatives(env, class, methods, sizeof methods / sizeof *methods);
}
