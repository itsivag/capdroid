// Records through AAudio: "aaudio" reads, "callback" is called, as music apps do, and "duplex" also plays silence meanwhile.
#include <jni.h>
#include <string.h>
#include <time.h>
#include <aaudio/AAudio.h>

static float *room;
static int size;
static _Atomic int got, problem;

static aaudio_data_callback_result_t heard(AAudioStream *stream, void *user, void *data, int32_t frames) {
    int channels = AAudioStream_getChannelCount(stream), at = got;
    for (int i = 0; i < frames && at < size; i++) room[at++] = ((float *)data)[i * channels];
    got = at;
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

static aaudio_data_callback_result_t silent(AAudioStream *stream, void *user, void *data, int32_t frames) {
    memset(data, 0, frames * AAudioStream_getChannelCount(stream) * sizeof(float));
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

static void failed(AAudioStream *stream, void *user, aaudio_result_t error) { problem = error; }

static AAudioStreamBuilder *builder(aaudio_direction_t direction, int channels) {
    AAudioStreamBuilder *it;
    AAudio_createStreamBuilder(&it);
    AAudioStreamBuilder_setDirection(it, direction);
    AAudioStreamBuilder_setFormat(it, AAUDIO_FORMAT_PCM_FLOAT);
    AAudioStreamBuilder_setChannelCount(it, channels);
    AAudioStreamBuilder_setPerformanceMode(it, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    AAudioStreamBuilder_setSharingMode(it, AAUDIO_SHARING_MODE_EXCLUSIVE);
    AAudioStreamBuilder_setErrorCallback(it, failed, NULL);
    return it;
}

JNIEXPORT jint JNICALL Java_dev_apkbox_mictest_Native_record(JNIEnv *env, jclass c, jstring how, jfloatArray into, jintArray facts) {
    const char *way = (*env)->GetStringUTFChars(env, how, NULL);
    int reads = !strcmp(way, "aaudio"), plays = !strcmp(way, "duplex");
    (*env)->ReleaseStringUTFChars(env, how, way);
    size = (*env)->GetArrayLength(env, into);
    room = (*env)->GetFloatArrayElements(env, into, NULL);
    memset(room, 0, size * sizeof(float));
    got = problem = 0;
    AAudioStream *in = NULL, *out = NULL;
    AAudioStreamBuilder *it = builder(AAUDIO_DIRECTION_INPUT, 1);
    if (!reads) AAudioStreamBuilder_setDataCallback(it, heard, NULL);
    int result = AAudioStreamBuilder_openStream(it, &in);
    AAudioStreamBuilder_delete(it);
    if (!result && plays) {
        it = builder(AAUDIO_DIRECTION_OUTPUT, 2);
        AAudioStreamBuilder_setDataCallback(it, silent, NULL);
        result = AAudioStreamBuilder_openStream(it, &out);
        AAudioStreamBuilder_delete(it);
        if (!result) result = AAudioStream_requestStart(out);
    }
    if (!result) {
        jint all[8] = {AAudioStream_getSampleRate(in), AAudioStream_getChannelCount(in), AAudioStream_getSharingMode(in), AAudioStream_getPerformanceMode(in),
                       AAudioStream_getFramesPerBurst(in), AAudioStream_getDeviceId(in), 0, 0};
        int want = all[0];     // a second
        if (want < size) size = want;
        result = AAudioStream_requestStart(in);
        for (int waited = 0; !result && got < size && waited < 500; ) {     // 5 s at most
            if (reads && all[1] == 1) {
                int n = AAudioStream_read(in, room + got, size - got < 480 ? size - got : 480, 100000000);
                if (n < 0) problem = n;
                if (n <= 0) waited += 10; else got += n;
                if (n < 0) break;
            } else {
                nanosleep(&(struct timespec){0, 10000000}, NULL);
                waited++;
            }
        }
        all[6] = problem;
        all[7] = AAudioStream_getXRunCount(in);
        AAudioStream_requestStop(in);
        (*env)->SetIntArrayRegion(env, facts, 0, 8, all);
    }
    if (out) { AAudioStream_requestStop(out); AAudioStream_close(out); }
    if (in) AAudioStream_close(in);
    (*env)->ReleaseFloatArrayElements(env, into, room, 0);
    return result ? result : got;
}
