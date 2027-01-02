// MediaCodecList and MediaCodec, with decoders for AAC and MP3 that are the Mac's (AudioToolbox). This phone has no other
// codecs of its own; CapDroid's bridge adds the Mac's video decoders in front of these methods. A buffer is decoded on the
// thread that queues it, which takes little time for sound, so there is no thread of the codec's own.
#include "media.h"

#include <AudioToolbox/AudioToolbox.h>

#include <algorithm>
#include <chrono>
#include <condition_variable>
#include <cstring>
#include <deque>
#include <map>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

namespace capmedia {
namespace {

struct Kind {
    const char* name;
    const char* type;
    AudioFormatID format;
};
constexpr Kind kKinds[] = {{"c2.capdroid.aac.decoder", "audio/mp4a-latm", kAudioFormatMPEG4AAC},
                           {"c2.capdroid.mp3.decoder", "audio/mpeg", kAudioFormatMPEGLayer3}};
constexpr int kCount = 2, kInputs = 4, kInputSize = 16384, kMostWaiting = 8;
constexpr int kEndOfStream = 4, kCodecConfig = 2;                  // MediaCodec.BUFFER_FLAG_*
constexpr int kTryLater = -1, kFormatChanged = -2;                 // MediaCodec.INFO_*
constexpr int kCallback = 1, kInputReady = 1, kOutputReady = 2, kNewFormat = 4;  // of MediaCodec's handler

/** A java.util.HashMap that is filled with what is given. */
struct Map {
    JNIEnv* env;
    jclass type;
    jmethodID put;
    jobject map;
    explicit Map(JNIEnv* env) : env(env), type(env->FindClass("java/util/HashMap")) {
        put = env->GetMethodID(type, "put", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;");
        map = env->NewObject(type, env->GetMethodID(type, "<init>", "()V"));
    }
    void add(const char* key, jobject value) {
        jstring k = env->NewStringUTF(key);
        env->CallObjectMethod(map, put, k, value);
        env->DeleteLocalRef(k);
    }
    void add(const char* key, const char* value) { add(key, env->NewStringUTF(value)); }
    void add(const char* key, int value) {
        jclass c = env->FindClass("java/lang/Integer");
        add(key, env->CallStaticObjectMethod(c, env->GetStaticMethodID(c, "valueOf", "(I)Ljava/lang/Integer;"), value));
    }
};

// ---- the list ---------------------------------------------------------------------------------------------------------------------

jobject capabilities(JNIEnv* env, const Kind& kind) {
    jclass level = env->FindClass("android/media/MediaCodecInfo$CodecProfileLevel");
    const std::vector<int> profiles = kind.format == kAudioFormatMPEG4AAC ? std::vector<int>{2, 5} : std::vector<int>{};  // AAC-LC and HE-AAC
    jobjectArray levels = env->NewObjectArray(profiles.size(), level, nullptr);
    for (size_t i = 0; i < profiles.size(); i++) {
        jobject one = env->NewObject(level, env->GetMethodID(level, "<init>", "()V"));
        env->SetIntField(one, env->GetFieldID(level, "profile", "I"), profiles[i]);
        env->SetObjectArrayElement(levels, i, one);
    }
    Map standard(env), info(env);
    standard.add("mime", kind.type);
    info.add("bitrate-range", "8000-510000");
    info.add("max-channel-count", "8");
    info.add("sample-rate-ranges", "8000,11025,12000,16000,22050,24000,32000,44100,48000");
    info.add("max-concurrent-instances", "32");
    jclass legacy = env->FindClass("android/media/MediaCodecInfo$CodecCapabilities$CodecCapsLegacyImpl");
    jobject impl = env->NewObject(legacy, env->GetMethodID(legacy, "<init>",
            "([Landroid/media/MediaCodecInfo$CodecProfileLevel;[IZLjava/util/Map;Ljava/util/Map;)V"),
            levels, env->NewIntArray(0), false, standard.map, info.map);
    if (env->ExceptionCheck()) return nullptr;
    jclass type = env->FindClass("android/media/MediaCodecInfo$CodecCapabilities");
    jmethodID init = env->GetMethodID(type, "<init>", "(Landroid/media/MediaCodecInfo$CodecCapabilities$CodecCapsIntf;)V");
    return init == nullptr ? nullptr : env->NewObject(type, init, impl);
}

const Kind* at(JNIEnv* env, jint index) {
    if (index >= 0 && index < kCount) return &kKinds[index];
    toss(env, "java/lang/IllegalArgumentException", "there is no such codec");
    return nullptr;
}

void registerList(JNIEnv* env) {
    static const JNINativeMethod list[] = {
        NATIVE("native_init", "()V", (JNIEnv*, jclass) {}),
        NATIVE("native_getCodecCount", "()I", (JNIEnv*, jclass) -> jint { return kCount; }),
        NATIVE("getCodecName", "(I)Ljava/lang/String;", (JNIEnv* env, jclass, jint i) -> jstring {
            const Kind* k = at(env, i);
            return k == nullptr ? nullptr : env->NewStringUTF(k->name);
        }),
        NATIVE("getCanonicalName", "(I)Ljava/lang/String;", (JNIEnv* env, jclass, jint i) -> jstring {
            const Kind* k = at(env, i);
            return k == nullptr ? nullptr : env->NewStringUTF(k->name);
        }),
        NATIVE("getAttributes", "(I)I", (JNIEnv*, jclass, jint) -> jint { return 4; }),  // in software
        NATIVE("getSecurityModel", "(I)I", (JNIEnv*, jclass, jint) -> jint { return 0; }),
        NATIVE("getSupportedTypes", "(I)[Ljava/lang/String;", (JNIEnv* env, jclass, jint i) -> jobjectArray {
            const Kind* k = at(env, i);
            return k == nullptr ? nullptr : env->NewObjectArray(1, env->FindClass("java/lang/String"), env->NewStringUTF(k->type));
        }),
        NATIVE("getCodecCapabilities", "(ILjava/lang/String;)Landroid/media/MediaCodecInfo$CodecCapabilities;",
               (JNIEnv* env, jclass, jint i, jstring) -> jobject {
            const Kind* k = at(env, i);
            return k == nullptr ? nullptr : capabilities(env, *k);
        }),
        NATIVE("findCodecByName", "(Ljava/lang/String;)I", (JNIEnv* env, jclass, jstring name) -> jint {
            const char* chars = env->GetStringUTFChars(name, nullptr);
            int found = -1;
            for (int i = 0; i < kCount; i++) if (strcmp(chars, kKinds[i].name) == 0) found = i;
            env->ReleaseStringUTFChars(name, chars);
            return found;
        }),
        NATIVE("native_getGlobalSettings", "()Ljava/util/Map;", (JNIEnv* env, jclass) -> jobject { return Map(env).map; }),
    };
    add(env, "android/media/MediaCodecList", list);
}

// ---- a decoder ----------------------------------------------------------------------------------------------------------------------

struct Output {
    std::vector<uint8_t> bytes;
    int64_t time = 0;
    int flags = 0;
};

struct Codec {
    const Kind* kind;
    std::mutex lock;
    std::condition_variable changed;
    jweak app = nullptr;
    bool configured = false, running = false, async = false, adts = false, formatTold = false;
    int rate = 44100, channels = 2;
    std::vector<uint8_t> config;  // AAC's AudioSpecificConfig
    AudioConverterRef converter = nullptr;
    std::vector<uint8_t> inputs[kInputs];
    std::deque<int> freeInputs;          // offered to the app when it asks
    std::deque<int> heldInputs;          // in callback mode: held back while much waits to be taken
    std::deque<std::pair<int, std::unique_ptr<Output>>> ready;
    std::map<int, std::unique_ptr<Output>> taken;
    int nextOutput = 0;

    ~Codec() { close(); }
    void close() {
        if (converter != nullptr) AudioConverterDispose(converter);
        converter = nullptr;
    }
};

/** The magic cookie that CoreAudio takes: MPEG-4's description of the stream around the AudioSpecificConfig. */
std::vector<uint8_t> cookie(const std::vector<uint8_t>& config) {
    const auto box = [](uint8_t tag, std::vector<uint8_t> in) {
        in.insert(in.begin(), {tag, static_cast<uint8_t>(in.size())});
        return in;
    };
    std::vector<uint8_t> decoder = {0x40, 0x15, 0, 0x18, 0, 0, 1, 0xf4, 0, 0, 1, 0xf4, 0};
    const std::vector<uint8_t> specific = box(5, config);
    decoder.insert(decoder.end(), specific.begin(), specific.end());
    std::vector<uint8_t> all = {0, 0, 0};
    for (const std::vector<uint8_t>& part : {box(4, decoder), box(6, {2})}) all.insert(all.end(), part.begin(), part.end());
    return box(3, all);
}

bool openConverter(Codec& c) {
    c.close();
    AudioStreamBasicDescription in = {}, out = {};
    in.mFormatID = c.kind->format;
    in.mSampleRate = c.rate;
    in.mChannelsPerFrame = c.channels;
    in.mFramesPerPacket = c.kind->format == kAudioFormatMPEG4AAC ? 1024 : c.rate >= 32000 ? 1152 : 576;
    out.mSampleRate = c.rate;
    out.mFormatID = kAudioFormatLinearPCM;
    out.mFormatFlags = kAudioFormatFlagIsPacked | kAudioFormatFlagIsSignedInteger;
    out.mChannelsPerFrame = c.channels;
    out.mBitsPerChannel = 16;
    out.mBytesPerFrame = out.mBytesPerPacket = 2 * c.channels;
    out.mFramesPerPacket = 1;
    if (AudioConverterNew(&in, &out, &c.converter) != noErr) {
        c.converter = nullptr;
        return false;
    }
    if (c.kind->format == kAudioFormatMPEG4AAC && !c.config.empty() && c.config.size() < 100) {
        const std::vector<uint8_t> magic = cookie(c.config);
        AudioConverterSetProperty(c.converter, kAudioConverterDecompressionMagicCookie, magic.size(), magic.data());
    }
    const UInt32 none = kConverterPrimeMethod_None;  // each packet gives all of its sound, as Android's decoders do
    AudioConverterSetProperty(c.converter, kAudioConverterPrimeMethod, sizeof none, &none);
    return true;
}

struct Packet {
    const uint8_t* data;
    UInt32 size, channels;
    bool given;
    AudioStreamPacketDescription description;
};

void decode(Codec& c, const uint8_t* data, size_t size, std::vector<uint8_t>& to) {
    if (c.adts && size > 7) {
        const size_t header = (data[1] & 1) != 0 ? 7 : 9;
        data += header;
        size -= header;
    }
    Packet packet = {data, static_cast<UInt32>(size), static_cast<UInt32>(c.channels), false, {}};
    auto give = [](AudioConverterRef, UInt32* count, AudioBufferList* list, AudioStreamPacketDescription** description, void* of) -> OSStatus {
        Packet* p = static_cast<Packet*>(of);
        if (p->given) {
            *count = 0;
            return 'done';
        }
        p->given = true;
        *count = 1;
        list->mBuffers[0] = {p->channels, p->size, const_cast<uint8_t*>(p->data)};
        p->description = {0, 0, p->size};
        if (description != nullptr) *description = &p->description;
        return noErr;
    };
    std::vector<uint8_t> part(8192 * c.channels);
    while (true) {
        UInt32 frames = part.size() / (2 * c.channels);
        AudioBufferList list = {1, {{static_cast<UInt32>(c.channels), static_cast<UInt32>(part.size()), part.data()}}};
        const OSStatus status = AudioConverterFillComplexBuffer(c.converter, give, &packet, &frames, &list, nullptr);
        to.insert(to.end(), part.begin(), part.begin() + frames * 2 * c.channels);
        if (status != noErr || frames == 0) break;
    }
}

jobject format(JNIEnv* env, const Codec& c, bool input) {
    Map map(env);
    map.add("mime", input ? c.kind->type : "audio/raw");
    map.add("sample-rate", c.rate);
    map.add("channel-count", c.channels);
    if (!input) map.add("pcm-encoding", 2);
    return map.map;
}

void post(JNIEnv* env, Codec& c, int what, int index, jobject with) {
    jobject app = env->NewLocalRef(c.app);
    if (app == nullptr) return;
    jclass type = env->FindClass("android/media/MediaCodec");
    env->CallVoidMethod(app, env->GetMethodID(type, "postEventFromNative", "(IIILjava/lang/Object;)V"), kCallback, what, index, with);
    report(env);
    env->DeleteLocalRef(type);
    env->DeleteLocalRef(app);
}

void fillInfo(JNIEnv* env, jobject info, const Output& o) {
    jclass type = env->GetObjectClass(info);
    env->CallVoidMethod(info, env->GetMethodID(type, "set", "(IIJI)V"), 0, static_cast<jint>(o.bytes.size()), static_cast<jlong>(o.time), o.flags);
    env->DeleteLocalRef(type);
}

/** In callback mode, an output goes to the app as soon as it is made. */
void tellOutputs(JNIEnv* env, Codec& c) {
    if (!c.async) return;
    while (!c.ready.empty()) {
        auto [index, output] = std::move(c.ready.front());
        c.ready.pop_front();
        if (!c.formatTold) {
            c.formatTold = true;
            post(env, c, kNewFormat, 0, format(env, c, false));
        }
        jclass type = env->FindClass("android/media/MediaCodec$BufferInfo");
        jobject info = env->NewObject(type, env->GetMethodID(type, "<init>", "()V"));
        fillInfo(env, info, *output);
        c.taken[index] = std::move(output);
        post(env, c, kOutputReady, index, info);
    }
}

void offer(JNIEnv* env, Codec& c, int index) {
    if (!c.async) {
        c.freeInputs.push_back(index);
    } else if (c.taken.size() >= kMostWaiting) {
        c.heldInputs.push_back(index);
    } else {
        post(env, c, kInputReady, index, nullptr);
    }
    c.changed.notify_all();
}

// MediaCodec.mNativeContext holds a number of this table. CapDroid's bridge marks its own codecs with numbers below zero.
std::mutex codecsLock;
std::map<jlong, std::shared_ptr<Codec>> codecs;
jlong last = 0;

jfieldID context(JNIEnv* env) {
    jclass type = env->FindClass("android/media/MediaCodec");
    jfieldID id = env->GetFieldID(type, "mNativeContext", "J");
    env->DeleteLocalRef(type);
    return id;
}

std::shared_ptr<Codec> codecOf(JNIEnv* env, jobject thiz) {
    const jlong id = env->GetLongField(thiz, context(env));
    std::lock_guard lock(codecsLock);
    const auto found = codecs.find(id);
    return found == codecs.end() ? nullptr : found->second;
}

void state(JNIEnv* env, const char* what) { toss(env, "java/lang/IllegalStateException", what); }

#define CODEC(...) \
    auto c = codecOf(env, thiz); \
    if (c == nullptr) { \
        state(env, "codec is released already"); \
        return __VA_ARGS__; \
    } \
    std::unique_lock lock(c->lock)

void release(JNIEnv* env, jobject thiz) {
    const jlong id = env->GetLongField(thiz, context(env));
    std::lock_guard lock(codecsLock);
    const auto found = codecs.find(id);
    if (found == codecs.end()) return;
    env->DeleteWeakGlobalRef(found->second->app);
    codecs.erase(found);
}

void forget(Codec& c) {
    c.freeInputs.clear();
    c.heldInputs.clear();
    c.ready.clear();
    c.taken.clear();
    if (c.converter != nullptr) AudioConverterReset(c.converter);
}

void offerAll(JNIEnv* env, Codec& c) {
    for (int i = 0; i < kInputs; i++) offer(env, c, i);
}

void unconfigure(JNIEnv* env, jobject thiz) {
    CODEC();
    forget(*c);
    c->close();
    c->configured = c->running = c->async = c->formatTold = c->adts = false;
    c->config.clear();
}

void setup(JNIEnv* env, jobject thiz, jstring name, jboolean nameIsType, jboolean encoder) {
    const char* chars = env->GetStringUTFChars(name, nullptr);
    const Kind* kind = nullptr;
    for (const Kind& k : kKinds) if (!encoder && strcasecmp(chars, nameIsType ? k.type : k.name) == 0) kind = &k;
    env->ReleaseStringUTFChars(name, chars);
    if (kind == nullptr) {
        toss(env, "java/lang/IllegalArgumentException", "this phone has no codec for that");
        return;
    }
    auto c = std::make_shared<Codec>();
    c->kind = kind;
    c->app = env->NewWeakGlobalRef(thiz);
    std::lock_guard lock(codecsLock);
    codecs[++last] = c;
    env->SetLongField(thiz, context(env), last);
}

void configure(JNIEnv* env, jobject thiz, jobjectArray keys, jobjectArray values, jint flags) {
    CODEC();
    if (c->configured || (flags & 1) != 0) {
        state(env, c->configured ? "the codec is configured already" : "this is no encoder");
        return;
    }
    jclass number = env->FindClass("java/lang/Number"), buffer = env->FindClass("java/nio/ByteBuffer");
    for (jsize i = 0; keys != nullptr && i < env->GetArrayLength(keys); i++) {
        jstring key = static_cast<jstring>(env->GetObjectArrayElement(keys, i));
        jobject value = env->GetObjectArrayElement(values, i);
        const char* chars = env->GetStringUTFChars(key, nullptr);
        const std::string name = chars;
        env->ReleaseStringUTFChars(key, chars);
        if (value != nullptr && env->IsInstanceOf(value, number)) {
            const int n = env->CallIntMethod(value, env->GetMethodID(number, "intValue", "()I"));
            if (name == "sample-rate") c->rate = n;
            else if (name == "channel-count") c->channels = n;
            else if (name == "is-adts") c->adts = n != 0;
        } else if (value != nullptr && name == "csd-0" && env->IsInstanceOf(value, buffer)) {
            const int from = env->CallIntMethod(value, env->GetMethodID(buffer, "position", "()I"));
            const int to = env->CallIntMethod(value, env->GetMethodID(buffer, "limit", "()I"));
            jbyteArray copy = env->NewByteArray(to - from);
            jobject view = env->CallObjectMethod(value, env->GetMethodID(buffer, "duplicate", "()Ljava/nio/ByteBuffer;"));
            env->CallObjectMethod(view, env->GetMethodID(buffer, "get", "([B)Ljava/nio/ByteBuffer;"), copy);
            c->config.resize(to - from);
            env->GetByteArrayRegion(copy, 0, to - from, reinterpret_cast<jbyte*>(c->config.data()));
        }
        env->DeleteLocalRef(value);
        env->DeleteLocalRef(key);
    }
    if (c->rate <= 0 || c->channels < 1 || c->channels > 8 || !openConverter(*c)) {
        toss(env, "java/lang/IllegalArgumentException", "the Mac cannot decode this sound");
        return;
    }
    c->configured = true;
}

void queueInput(JNIEnv* env, jobject thiz, jint index, jint offset, jint size, jlong time, jint flags) {
    CODEC();
    if (!c->running || index < 0 || index >= kInputs) {
        state(env, "no such buffer to queue");
        return;
    }
    if (offset < 0 || size < 0 || offset + size > static_cast<int>(c->inputs[index].size())) {
        toss(env, "java/lang/IllegalArgumentException", "the buffer is not that large");
        return;
    }
    const uint8_t* data = c->inputs[index].data() + offset;
    auto output = std::make_unique<Output>();
    output->time = time;
    output->flags = flags & kEndOfStream;
    if ((flags & kCodecConfig) != 0) {
        c->config.assign(data, data + size);
        openConverter(*c);
    } else if (size > 0) {
        decode(*c, data, size, output->bytes);
    }
    if (!output->bytes.empty() || output->flags != 0) c->ready.emplace_back(c->nextOutput++, std::move(output));
    tellOutputs(env, *c);
    if ((flags & kEndOfStream) == 0) offer(env, *c, index);
    c->changed.notify_all();
}

template <typename F>
int wait(Codec& c, std::unique_lock<std::mutex>& lock, jlong microseconds, F there) {
    if (microseconds < 0) c.changed.wait(lock, [&] { return !c.running || there(); });
    else c.changed.wait_for(lock, std::chrono::microseconds(microseconds), [&] { return !c.running || there(); });
    return c.running && there();
}

jint dequeueInput(JNIEnv* env, jobject thiz, jlong timeout) {
    CODEC(kTryLater);
    if (!c->running || c->async) {
        state(env, "the codec is not running in the mode of dequeuing");
        return kTryLater;
    }
    if (!wait(*c, lock, timeout, [&] { return !c->freeInputs.empty() && c->ready.size() < kMostWaiting; })) return kTryLater;
    const int index = c->freeInputs.front();
    c->freeInputs.pop_front();
    return index;
}

jint dequeueOutput(JNIEnv* env, jobject thiz, jobject info, jlong timeout) {
    CODEC(kTryLater);
    if (!c->running || c->async) {
        state(env, "the codec is not running in the mode of dequeuing");
        return kTryLater;
    }
    if (!wait(*c, lock, timeout, [&] { return !c->ready.empty(); })) return kTryLater;
    if (!c->formatTold) {
        c->formatTold = true;
        return kFormatChanged;
    }
    auto [index, output] = std::move(c->ready.front());
    c->ready.pop_front();
    fillInfo(env, info, *output);
    c->taken[index] = std::move(output);
    c->changed.notify_all();
    return index;
}

void releaseOutput(JNIEnv* env, jobject thiz, jint index) {
    CODEC();
    if (c->taken.erase(index) == 0) {
        state(env, "no such buffer to release");
        return;
    }
    if (!c->heldInputs.empty() && c->taken.size() < kMostWaiting) {
        const int input = c->heldInputs.front();
        c->heldInputs.pop_front();
        post(env, *c, kInputReady, input, nullptr);
    }
}

/** A buffer over the codec's memory: a new one each time, as Java invalidates the ones that it gave back. */
jobject bufferOf(JNIEnv* env, jobject thiz, jboolean input, jint index) {
    CODEC(nullptr);
    if (input) {
        if (index < 0 || index >= kInputs) return nullptr;
        c->inputs[index].resize(kInputSize);
        return env->NewDirectByteBuffer(c->inputs[index].data(), kInputSize);
    }
    const auto found = c->taken.find(index);
    if (found == c->taken.end()) return nullptr;
    static uint8_t empty;
    std::vector<uint8_t>& bytes = found->second->bytes;
    return env->NewDirectByteBuffer(bytes.empty() ? &empty : bytes.data(), bytes.size());
}

void registerCodec(JNIEnv* env) {
    static const JNINativeMethod methods[] = {
        NATIVE("native_init", "()V", (JNIEnv*, jclass) {}),
        NATIVE("native_setup", "(Ljava/lang/String;ZZII)V", (JNIEnv* env, jobject thiz, jstring name, jboolean isType, jboolean encoder, jint, jint) {
            setup(env, thiz, name, isType, encoder);
        }),
        {"native_release", "()V", reinterpret_cast<void*>(release)},
        {"native_finalize", "()V", reinterpret_cast<void*>(release)},
        {"native_reset", "()V", reinterpret_cast<void*>(unconfigure)},
        {"native_stop", "()V", reinterpret_cast<void*>(unconfigure)},
        NATIVE("native_configure", "([Ljava/lang/String;[Ljava/lang/Object;Landroid/view/Surface;Landroid/media/MediaCrypto;Landroid/os/IHwBinder;I)V",
               (JNIEnv* env, jobject thiz, jobjectArray keys, jobjectArray values, jobject, jobject, jobject, jint flags) { configure(env, thiz, keys, values, flags); }),
        NATIVE("native_setCallback", "(Landroid/media/MediaCodec$Callback;)V", (JNIEnv* env, jobject thiz, jobject callback) {
            CODEC();
            c->async = callback != nullptr;
        }),
        NATIVE("native_start", "()V", (JNIEnv* env, jobject thiz) {
            CODEC();
            if (!c->configured) {
                state(env, "the codec is not configured");
                return;
            }
            if (c->running && !c->async) return;
            c->running = true;
            offerAll(env, *c);
        }),
        NATIVE("native_flush", "()V", (JNIEnv* env, jobject thiz) {
            CODEC();
            if (!c->running) {
                state(env, "the codec is not running");
                return;
            }
            forget(*c);
            if (!c->async) offerAll(env, *c);  // in callback mode, start() offers them again
        }),
        {"native_queueInputBuffer", "(IIIJI)V", reinterpret_cast<void*>(queueInput)},
        {"native_dequeueInputBuffer", "(J)I", reinterpret_cast<void*>(dequeueInput)},
        {"native_dequeueOutputBuffer", "(Landroid/media/MediaCodec$BufferInfo;J)I", reinterpret_cast<void*>(dequeueOutput)},
        NATIVE("releaseOutputBuffer", "(IZZJ)V", (JNIEnv* env, jobject thiz, jint index, jboolean, jboolean, jlong) { releaseOutput(env, thiz, index); }),
        {"getBuffer", "(ZI)Ljava/nio/ByteBuffer;", reinterpret_cast<void*>(bufferOf)},
        NATIVE("getBuffers", "(Z)[Ljava/nio/ByteBuffer;", (JNIEnv* env, jobject thiz, jboolean input) -> jobjectArray {
            if (!input) return env->NewObjectArray(0, env->FindClass("java/nio/ByteBuffer"), nullptr);
            jobjectArray all = env->NewObjectArray(kInputs, env->FindClass("java/nio/ByteBuffer"), nullptr);
            for (int i = 0; i < kInputs; i++) env->SetObjectArrayElement(all, i, bufferOf(env, thiz, true, i));
            return all;
        }),
        NATIVE("getImage", "(ZI)Landroid/media/Image;", (JNIEnv*, jobject, jboolean, jint) -> jobject { return nullptr; }),
        NATIVE("getFormatNative", "(Z)Ljava/util/Map;", (JNIEnv* env, jobject thiz, jboolean input) -> jobject {
            CODEC(nullptr);
            return format(env, *c, input);
        }),
        NATIVE("getOutputFormatNative", "(I)Ljava/util/Map;", (JNIEnv* env, jobject thiz, jint) -> jobject {
            CODEC(nullptr);
            return format(env, *c, false);
        }),
        NATIVE("getCanonicalName", "()Ljava/lang/String;", (JNIEnv* env, jobject thiz) -> jstring {
            CODEC(nullptr);
            return env->NewStringUTF(c->kind->name);
        }),
        NATIVE("getOwnCodecInfo", "()Landroid/media/MediaCodecInfo;", (JNIEnv* env, jobject thiz) -> jobject {
            CODEC(nullptr);
            jclass list = env->FindClass("android/media/MediaCodecList");
            jmethodID info = env->GetStaticMethodID(list, "getInfoFor", "(Ljava/lang/String;)Landroid/media/MediaCodecInfo;");
            return env->CallStaticObjectMethod(list, info, env->NewStringUTF(c->kind->name));
        }),
        NATIVE("setParameters", "([Ljava/lang/String;[Ljava/lang/Object;)V", (JNIEnv*, jobject, jobjectArray, jobjectArray) {}),
        NATIVE("native_getMetrics", "()Landroid/os/PersistableBundle;", (JNIEnv*, jobject) -> jobject { return nullptr; }),
        NATIVE("native_enableOnFrameRenderedListener", "(Z)V", (JNIEnv*, jobject, jboolean) {}),
        NATIVE("native_enableOnFirstTunnelFrameReadyListener", "(Z)V", (JNIEnv*, jobject, jboolean) {}),
        NATIVE("native_setSurface", "(Landroid/view/Surface;)V", (JNIEnv* env, jobject, jobject) { state(env, "a decoder of sound has no surface"); }),
        NATIVE("createInputSurface", "()Landroid/view/Surface;", (JNIEnv* env, jobject) -> jobject {
            state(env, "this is no encoder");
            return nullptr;
        }),
        NATIVE("native_createPersistentInputSurface", "()Landroid/media/MediaCodec$PersistentSurface;", (JNIEnv*, jclass) -> jobject { return nullptr; }),
    };
    add(env, "android/media/MediaCodec", methods);
}

}  // namespace

void registerDecoders(JNIEnv* env) {
    registerList(env);
    registerCodec(env);
}

}  // namespace capmedia
