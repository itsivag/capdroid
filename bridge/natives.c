// Lets static Java methods answer for native methods of Android's own classes. apksim leaves most of the media classes'
// native half out, or has it for sound only. Each native method gets a small function of its own from libffi, which calls the
// Java method with the same name and arguments. If that calls Natives.pass(), apksim's own function answers instead.
#include <dlfcn.h>
#include <ffi/ffi.h>
#include <jni.h>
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
    case 'I': return &ffi_type_sint32;
    case 'J': return &ffi_type_sint64;
    case 'F': return &ffi_type_float;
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

int registerNatives(JNIEnv *env, jclass class) {
    static const JNINativeMethod methods[] = {
        {"pass", "()V", pass}, {"install", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;ZJLjava/lang/reflect/Method;)Z", install},
    };
    return (*env)->RegisterNatives(env, class, methods, sizeof methods / sizeof *methods);
}
