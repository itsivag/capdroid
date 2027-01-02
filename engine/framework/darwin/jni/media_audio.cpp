// Sound: the native half of AudioTrack, SoundPool and of MediaPlayer for files of sound only. What an app plays goes to an
// AudioQueue of the Mac, or with `--audio null` nowhere, at the speed of a clock: positions and notifications are the same.
// The microphone is never opened: an AudioRecord does not come to life. ToneGenerator plays no tones and says so.
#include "media.h"

#include <AudioToolbox/AudioToolbox.h>
#include <android-base/properties.h>
#include <utils/Timers.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <cstring>
#include <fcntl.h>
#include <functional>
#include <map>
#include <memory>
#include <mutex>
#include <thread>
#include <unistd.h>
#include <vector>

namespace capmedia {
namespace {

// AudioFormat's encodings
constexpr int kPcm16 = 2, kPcm8 = 3, kFloat = 4, kPcm24 = 21, kPcm32 = 22;

int bytesPerSample(int encoding) {
    switch (encoding) {
        case kPcm16: return 2;
        case kPcm8: return 1;
        case kFloat: case kPcm32: return 4;
        case kPcm24: return 3;
        default: return 0;
    }
}

bool silent() { return android::base::GetProperty("debug.capdroid.audio", "") == "null"; }

/**
 * One stream of sound: a ring that the app fills, or for static sound the whole of it. A thread takes from it: the
 * AudioQueue's, or one that goes by the clock.
 */
class Stream {
public:
    enum State { kStopped, kPlaying, kPaused };
    enum Event { kMarker = 3, kPeriod = 4, kEnd = 100 };

    Stream(int rate, int channels, int encoding, int64_t capacity, bool isStatic, std::function<void(int)> tell)
          : rate(rate), channels(channels), encoding(encoding), frame(channels * bytesPerSample(encoding)), capacity(capacity),
            isStatic(isStatic), mTell(std::move(tell)), mData(capacity * frame) {
        if (silent() || !open()) mClock = std::thread([this] { byTheClock(); });
    }

    ~Stream() {
        mDead = true;
        if (mQueue != nullptr) AudioQueueDispose(mQueue, true);
        if (mClock.joinable()) mClock.join();
    }

    const int rate, channels, encoding, frame;
    const int64_t capacity;  // in frames
    const bool isStatic;

    void play() {
        std::unique_lock lock(mLock);
        if (mState == kPlaying && !mDraining) return;
        if (mState == kStopped && !isStatic && mDrained) mWritten = mTaken = mPlayed = 0;
        mDrained = false;
        mDraining = false;
        mState = kPlaying;
        if (mQueue != nullptr) {
            if (!mPrimed) {
                mPrimed = true;
                lock.unlock();
                for (AudioQueueBufferRef b : mBuffers) fill(b);
            } else {
                lock.unlock();
            }
            AudioQueueStart(mQueue, nullptr);
        }
    }

    void pause() {
        {
            std::lock_guard lock(mLock);
            if (mState != kPlaying) return;
            mState = kPaused;
            mDraining = false;
            mChanged.notify_all();
        }
        if (mQueue != nullptr) AudioQueuePause(mQueue);
    }

    /** What is there is still heard. */
    void stop() {
        std::lock_guard lock(mLock);
        if (mState == kPlaying && !isStatic && mTaken < mWritten) {
            mDraining = true;
        } else {
            mDrained = mState != kStopped;
            mState = kStopped;
        }
        mChanged.notify_all();
    }

    void flush() {
        std::lock_guard lock(mLock);
        if (mState == kPlaying || isStatic) return;
        mWritten = mTaken = mPlayed = 0;
        mChanged.notify_all();
    }

    /** Frames that found room, waiting for room if asked to and while it plays. */
    int64_t write(const uint8_t* from, int64_t frames, bool wait) {
        std::unique_lock lock(mLock);
        if (isStatic) {
            const int64_t n = std::min(frames, capacity);
            memcpy(mData.data(), from, n * frame);
            mWritten = n;
            return n;
        }
        int64_t done = 0;
        while (!mDead) {
            const int64_t n = std::min(frames - done, capacity - (mWritten - mTaken));
            for (int64_t i = 0; i < n;) {
                const int64_t at = (mWritten + i) % capacity, part = std::min(n - i, capacity - at);
                memcpy(&mData[at * frame], from + (done + i) * frame, part * frame);
                i += part;
            }
            mWritten += n;
            done += n;
            if (done == frames || !wait || mState != kPlaying) break;
            mChanged.wait_for(lock, std::chrono::milliseconds(100));
        }
        return done;
    }

    int64_t played() {
        std::lock_guard lock(mLock);
        return mPlayed;
    }
    int64_t written() {
        std::lock_guard lock(mLock);
        return mWritten;
    }
    bool timestamp(int64_t* frames, int64_t* nanos) {
        std::lock_guard lock(mLock);
        *frames = mPlayed;
        *nanos = mPlayedAt;
        return mState == kPlaying && mPlayed > 0;
    }
    State state() {
        std::lock_guard lock(mLock);
        return mState;
    }
    int underruns() {
        std::lock_guard lock(mLock);
        return mUnderruns;
    }

    void volume(float left, float right) {
        if (mQueue == nullptr) return;
        const float loud = std::max(left, right);
        AudioQueueSetParameter(mQueue, kAudioQueueParam_Volume, loud);
        AudioQueueSetParameter(mQueue, kAudioQueueParam_Pan, loud > 0 ? (right - left) / loud : 0);
    }

    void tune(float speed, float pitch) {
        {
            std::lock_guard lock(mLock);
            mSpeed = speed;
        }
        if (mQueue != nullptr) {
            AudioQueueSetParameter(mQueue, kAudioQueueParam_PlayRate, speed);
            AudioQueueSetParameter(mQueue, kAudioQueueParam_Pitch, 1200 * std::log2(pitch));
        }
    }

    // Static sound

    /** Where to go on from, for static sound and after a stop. */
    bool seek(int64_t to) {
        std::lock_guard lock(mLock);
        if (to < 0 || to > mWritten) return false;
        mTaken = mPlayed = to;
        mEnded = false;
        return true;
    }
    void loop(int64_t from, int64_t to, int times) {
        std::lock_guard lock(mLock);
        mLoopFrom = from;
        mLoopTo = to;
        mLoops = times;
    }
    void marker(int64_t at) {
        std::lock_guard lock(mLock);
        mMarker = at;
    }
    void period(int64_t every) {
        std::lock_guard lock(mLock);
        mPeriod = every;
        mNextPeriod = every == 0 ? 0 : mPlayed + every;
    }
    int64_t marker() { return mMarker; }
    int64_t period() { return mPeriod; }

private:
    /** Takes up to `n` frames to `out`, or nowhere. */
    int64_t take(uint8_t* out, int64_t n) {
        if (mState != kPlaying) return 0;
        int64_t got = 0;
        while (got < n) {
            int64_t at, part;
            if (isStatic) {
                const bool looping = mLoops != 0 && mLoopTo > mLoopFrom && mTaken <= mLoopTo;
                part = std::min(n - got, (looping ? mLoopTo : mWritten) - mTaken);
                at = mTaken;
                if (part <= 0) {
                    if (!looping) break;
                    mTaken = mLoopFrom;
                    if (mLoops > 0) --mLoops;
                    continue;
                }
            } else {
                at = mTaken % capacity;
                part = std::min({n - got, mWritten - mTaken, capacity - at});
                if (part <= 0) break;
            }
            if (out != nullptr) memcpy(out + got * frame, &mData[at * frame], part * frame);
            mTaken += part;
            got += part;
        }
        if (got < n && !isStatic && !mDraining && mWritten > 0 && got > 0) ++mUnderruns;
        mChanged.notify_all();
        return got;
    }

    /** Notes that this many frames were heard, and returns what there is to tell. */
    std::vector<int> heard(int64_t frames) {
        std::vector<int> events;
        const int64_t before = mPlayed;
        mPlayed += frames;
        mPlayedAt = systemTime(SYSTEM_TIME_MONOTONIC);
        if (mMarker > 0 && before < mMarker && mPlayed >= mMarker) events.push_back(kMarker);
        if (mPeriod > 0 && mPlayed >= mNextPeriod) {
            events.push_back(kPeriod);
            mNextPeriod += mPeriod;
        }
        if (mState == kPlaying && mTaken >= mWritten && mPlayed >= mTaken) {
            if (mDraining) {
                mDraining = false;
                mDrained = true;
                mState = kStopped;
            } else if (isStatic && !mEnded && mWritten > 0 && mLoops == 0) {
                mEnded = true;
                events.push_back(kEnd);
            }
        }
        return events;
    }

    void byTheClock() {
        nsecs_t last = systemTime(SYSTEM_TIME_MONOTONIC);
        double due = 0;
        while (!mDead) {
            usleep(5000);
            const nsecs_t now = systemTime(SYSTEM_TIME_MONOTONIC);
            std::vector<int> events;
            {
                std::lock_guard lock(mLock);
                if (mState == kPlaying) {
                    due += (now - last) * 1e-9 * rate * mSpeed;
                    const int64_t n = static_cast<int64_t>(due), got = take(nullptr, n);
                    due = got < n ? 0 : due - got;
                    events = heard(got);
                } else {
                    due = 0;
                }
            }
            last = now;
            for (int e : events) mTell(e);
        }
    }

    // The Mac's output

    bool open() {
        AudioStreamBasicDescription as = {};
        as.mSampleRate = rate;
        as.mFormatID = kAudioFormatLinearPCM;
        as.mFormatFlags = kAudioFormatFlagIsPacked | (encoding == kFloat ? kAudioFormatFlagIsFloat : encoding == kPcm8 ? 0 : kAudioFormatFlagIsSignedInteger);
        as.mChannelsPerFrame = channels;
        as.mBitsPerChannel = bytesPerSample(encoding) * 8;
        as.mBytesPerFrame = as.mBytesPerPacket = frame;
        as.mFramesPerPacket = 1;
        auto made = [](void* self, AudioQueueRef, AudioQueueBufferRef b) { static_cast<Stream*>(self)->fill(b); };
        if (AudioQueueNewOutput(&as, made, this, nullptr, nullptr, 0, &mQueue) != noErr) {
            LOG(WARNING) << "the Mac has no output for " << channels << " channels at " << rate << " Hz: it is not heard";
            mQueue = nullptr;
            return false;
        }
        const UInt32 on = 1;
        AudioQueueSetProperty(mQueue, kAudioQueueProperty_EnableTimePitch, &on, sizeof on);
        mChunk = std::max(rate / 100, 64);
        for (AudioQueueBufferRef& b : mBuffers) AudioQueueAllocateBuffer(mQueue, mChunk * frame, &b);
        return true;
    }

    /** A buffer comes back: what it held was heard. It goes out again with the next part, and with silence for what is missing. */
    void fill(AudioQueueBufferRef b) {
        std::vector<int> events;
        {
            std::lock_guard lock(mLock);
            if (mDead) return;
            events = heard(reinterpret_cast<intptr_t>(b->mUserData));
            uint8_t* out = static_cast<uint8_t*>(b->mAudioData);
            const int64_t got = take(out, mChunk);
            memset(out + got * frame, encoding == kPcm8 ? 0x80 : 0, (mChunk - got) * frame);
            b->mUserData = reinterpret_cast<void*>(got);
            b->mAudioDataByteSize = mChunk * frame;
        }
        AudioQueueEnqueueBuffer(mQueue, b, 0, nullptr);
        for (int e : events) mTell(e);
    }

    std::function<void(int)> mTell;
    std::vector<uint8_t> mData;
    std::mutex mLock;
    std::condition_variable mChanged;
    std::atomic<bool> mDead = false;
    std::thread mClock;
    AudioQueueRef mQueue = nullptr;
    AudioQueueBufferRef mBuffers[3] = {};
    int mChunk = 0;
    bool mPrimed = false;
    State mState = kStopped;
    bool mDraining = false, mDrained = false, mEnded = false;
    float mSpeed = 1;
    int64_t mWritten = 0, mTaken = 0, mPlayed = 0, mPlayedAt = 0;
    int64_t mLoopFrom = 0, mLoopTo = 0, mMarker = 0, mPeriod = 0, mNextPeriod = 0;
    int mLoops = 0, mUnderruns = 0;
};

// The session numbers of all players, records and effects
std::atomic<int> sessions = 8, players = 1;

// ---- AudioTrack -------------------------------------------------------------------------------------------------------------------

struct Track {
    std::unique_ptr<Stream> stream;
    jobject weak = nullptr;
    float speed = 1, pitch = 1;
    int playbackRate = 0;
};

// AudioTrack.mNativeTrackInJavaObj holds a number of this table: a method may run while another thread releases the track
std::mutex tracksLock;
std::map<jlong, std::shared_ptr<Track>> tracks;
jlong lastTrack = 0;

jfieldID trackField(JNIEnv* env, jobject thiz) {
    jclass type = env->FindClass("android/media/AudioTrack");
    jfieldID id = env->GetFieldID(type, "mNativeTrackInJavaObj", "J");
    env->DeleteLocalRef(type);
    return id;
}

std::shared_ptr<Track> trackOf(JNIEnv* env, jobject thiz) {
    const jlong id = env->GetLongField(thiz, trackField(env, thiz));
    std::lock_guard lock(tracksLock);
    const auto found = tracks.find(id);
    return found == tracks.end() ? nullptr : found->second;
}

void releaseTrack(JNIEnv* env, jobject thiz) {
    const jlong id = env->GetLongField(thiz, trackField(env, thiz));
    env->SetLongField(thiz, trackField(env, thiz), 0);
    std::shared_ptr<Track> gone;
    {
        std::lock_guard lock(tracksLock);
        const auto found = tracks.find(id);
        if (found == tracks.end()) return;
        gone = found->second;
        tracks.erase(found);
    }
    gone->stream->stop();
    env->DeleteGlobalRef(gone->weak);
    gone->weak = nullptr;
}

int callInt(JNIEnv* env, jobject on, const char* method) {
    jclass type = env->GetObjectClass(on);
    const int value = env->CallIntMethod(on, env->GetMethodID(type, method, "()I"));
    env->DeleteLocalRef(type);
    return value;
}

jint setup(JNIEnv* env, jobject thiz, jobject weak, jintArray sampleRate, jobject masks, jint encoding, jint bytes, jint mode, jintArray session) {
    jint rate = 0, id = 0;
    env->GetIntArrayRegion(sampleRate, 0, 1, &rate);
    env->GetIntArrayRegion(session, 0, 1, &id);
    if (rate == 0) rate = 48000;
    if (id == 0) id = ++sessions;
    const int channels = callInt(env, masks, "getChannelCount");
    if (bytesPerSample(encoding) == 0 || channels < 1) {
        LOG(WARNING) << "an AudioTrack of an encoding that only hardware decodes: " << encoding;
        return -20;
    }
    env->SetIntArrayRegion(sampleRate, 0, 1, &rate);
    env->SetIntArrayRegion(session, 0, 1, &id);
    auto track = std::make_shared<Track>();
    track->weak = env->NewGlobalRef(weak);
    track->playbackRate = rate;
    jobject told = env->NewGlobalRef(weak);  // the stream's own, which goes with the track object
    auto tell = [told](int what) {
        if (what == Stream::kEnd) return;
        JNIEnv* env = environment();
        jclass type = env->FindClass("android/media/AudioTrack");
        env->CallStaticVoidMethod(type, env->GetStaticMethodID(type, "postEventFromNative", "(Ljava/lang/Object;IIILjava/lang/Object;)V"), told, what, 0, 0, nullptr);
        report(env);
        env->DeleteLocalRef(type);
    };
    const int frame = channels * bytesPerSample(encoding);
    track->stream = std::make_unique<Stream>(rate, channels, encoding, std::max(bytes / frame, 1), mode == 0, tell);
    std::lock_guard lock(tracksLock);
    tracks[++lastTrack] = track;
    env->SetLongField(thiz, trackField(env, thiz), lastTrack);
    return 0;
}

/** Writes `count` items of `size` bytes each, from an array or a direct buffer; returns how many found room. */
jint writeTrack(JNIEnv* env, jobject thiz, const uint8_t* from, jint count, int size, bool wait) {
    auto track = trackOf(env, thiz);
    if (track == nullptr) return -3;  // ERROR_INVALID_OPERATION
    const int frame = track->stream->frame;
    return static_cast<jint>(track->stream->write(from, static_cast<int64_t>(count) * size / frame, wait) * frame / size);
}

#define TRACK(...) \
    auto track = trackOf(env, thiz); \
    if (track == nullptr) return __VA_ARGS__

void retune(Track& t) {
    const float rates = static_cast<float>(t.playbackRate) / t.stream->rate;
    t.stream->tune(t.speed * rates, t.pitch * rates);
}

void registerTrack(JNIEnv* env) {
    static const JNINativeMethod methods[] = {
        NATIVE("native_setup", "(Ljava/lang/Object;Ljava/lang/Object;[ILjava/lang/Object;III[ILandroid/os/Parcel;JZILjava/lang/Object;Ljava/lang/String;Ljava/lang/String;)I",
               (JNIEnv* env, jobject thiz, jobject weak, jobject, jintArray rate, jobject masks, jint encoding, jint bytes, jint mode, jintArray session,
                jobject, jlong, jboolean, jint, jobject, jstring, jstring) -> jint { return setup(env, thiz, weak, rate, masks, encoding, bytes, mode, session); }),
        {"native_finalize", "()V", reinterpret_cast<void*>(releaseTrack)},
        {"native_release", "()V", reinterpret_cast<void*>(releaseTrack)},
        NATIVE("native_start", "()V", (JNIEnv* env, jobject thiz) { TRACK(); track->stream->play(); }),
        NATIVE("native_stop", "()V", (JNIEnv* env, jobject thiz) { TRACK(); track->stream->stop(); }),
        NATIVE("native_pause", "()V", (JNIEnv* env, jobject thiz) { TRACK(); track->stream->pause(); }),
        NATIVE("native_flush", "()V", (JNIEnv* env, jobject thiz) { TRACK(); track->stream->flush(); }),
        NATIVE("native_write_byte", "([BIIIZ)I", (JNIEnv* env, jobject thiz, jbyteArray data, jint offset, jint count, jint, jboolean wait) -> jint {
            std::vector<uint8_t> copy(count);
            env->GetByteArrayRegion(data, offset, count, reinterpret_cast<jbyte*>(copy.data()));
            return writeTrack(env, thiz, copy.data(), count, 1, wait);
        }),
        NATIVE("native_write_short", "([SIIIZ)I", (JNIEnv* env, jobject thiz, jshortArray data, jint offset, jint count, jint, jboolean wait) -> jint {
            std::vector<jshort> copy(count);
            env->GetShortArrayRegion(data, offset, count, copy.data());
            return writeTrack(env, thiz, reinterpret_cast<uint8_t*>(copy.data()), count, 2, wait);
        }),
        NATIVE("native_write_float", "([FIIIZ)I", (JNIEnv* env, jobject thiz, jfloatArray data, jint offset, jint count, jint, jboolean wait) -> jint {
            std::vector<jfloat> copy(count);
            env->GetFloatArrayRegion(data, offset, count, copy.data());
            return writeTrack(env, thiz, reinterpret_cast<uint8_t*>(copy.data()), count, 4, wait);
        }),
        NATIVE("native_write_native_bytes", "(Ljava/nio/ByteBuffer;IIIZ)I", (JNIEnv* env, jobject thiz, jobject data, jint position, jint count, jint, jboolean wait) -> jint {
            const uint8_t* from = static_cast<uint8_t*>(env->GetDirectBufferAddress(data));
            return from == nullptr ? -2 : writeTrack(env, thiz, from + position, count, 1, wait);
        }),
        NATIVE("native_reload_static", "()I", (JNIEnv* env, jobject thiz) -> jint { TRACK(-3); return track->stream->seek(0) ? 0 : -3; }),
        NATIVE("native_get_buffer_size_frames", "()I", (JNIEnv* env, jobject thiz) -> jint { TRACK(-3); return track->stream->capacity; }),
        NATIVE("native_set_buffer_size_frames", "(I)I", (JNIEnv* env, jobject thiz, jint) -> jint { TRACK(-3); return track->stream->capacity; }),
        NATIVE("native_get_buffer_capacity_frames", "()I", (JNIEnv* env, jobject thiz) -> jint { TRACK(-3); return track->stream->capacity; }),
        NATIVE("native_setVolume", "(FF)V", (JNIEnv* env, jobject thiz, jfloat l, jfloat r) { TRACK(); track->stream->volume(l, r); }),
        NATIVE("native_set_playback_rate", "(I)I", (JNIEnv* env, jobject thiz, jint rate) -> jint {
            TRACK(-3);
            if (rate <= 0) return -2;
            track->playbackRate = rate;
            retune(*track);
            return 0;
        }),
        NATIVE("native_get_playback_rate", "()I", (JNIEnv* env, jobject thiz) -> jint { TRACK(-3); return track->playbackRate; }),
        NATIVE("native_set_playback_params", "(Landroid/media/PlaybackParams;)V", (JNIEnv* env, jobject thiz, jobject params) {
            TRACK();
            jclass type = env->GetObjectClass(params);
            for (const bool speed : {true, false}) {
                const float value = env->CallFloatMethod(params, env->GetMethodID(type, speed ? "getSpeed" : "getPitch", "()F"));
                if (env->ExceptionCheck()) env->ExceptionClear();  // not set: stays as it is
                else if (value > 0) (speed ? track->speed : track->pitch) = value;
            }
            retune(*track);
        }),
        NATIVE("native_get_playback_params", "()Landroid/media/PlaybackParams;", (JNIEnv* env, jobject thiz) -> jobject {
            TRACK(nullptr);
            jclass type = env->FindClass("android/media/PlaybackParams");
            jobject params = env->NewObject(type, env->GetMethodID(type, "<init>", "()V"));
            env->CallObjectMethod(params, env->GetMethodID(type, "allowDefaults", "()Landroid/media/PlaybackParams;"));
            env->CallObjectMethod(params, env->GetMethodID(type, "setSpeed", "(F)Landroid/media/PlaybackParams;"), track->speed);
            env->CallObjectMethod(params, env->GetMethodID(type, "setPitch", "(F)Landroid/media/PlaybackParams;"), track->pitch);
            return params;
        }),
        NATIVE("native_set_marker_pos", "(I)I", (JNIEnv* env, jobject thiz, jint at) -> jint { TRACK(-3); track->stream->marker(at); return 0; }),
        NATIVE("native_get_marker_pos", "()I", (JNIEnv* env, jobject thiz) -> jint { TRACK(0); return track->stream->marker(); }),
        NATIVE("native_set_pos_update_period", "(I)I", (JNIEnv* env, jobject thiz, jint every) -> jint { TRACK(-3); track->stream->period(every); return 0; }),
        NATIVE("native_get_pos_update_period", "()I", (JNIEnv* env, jobject thiz) -> jint { TRACK(0); return track->stream->period(); }),
        NATIVE("native_get_written_frames_count", "()J", (JNIEnv* env, jobject thiz) -> jlong { TRACK(0); return track->stream->written(); }),
        NATIVE("native_set_position", "(I)I", (JNIEnv* env, jobject thiz, jint to) -> jint { TRACK(-3); return track->stream->seek(to) ? 0 : -2; }),
        NATIVE("native_get_position", "()I", (JNIEnv* env, jobject thiz) -> jint { TRACK(0); return static_cast<jint>(track->stream->played()); }),
        NATIVE("native_get_latency", "()I", (JNIEnv*, jobject) -> jint { return 30; }),
        NATIVE("native_get_underrun_count", "()I", (JNIEnv* env, jobject thiz) -> jint { TRACK(0); return track->stream->underruns(); }),
        NATIVE("native_get_flags", "()I", (JNIEnv*, jobject) -> jint { return 0; }),
        NATIVE("native_get_timestamp", "([J)I", (JNIEnv* env, jobject thiz, jlongArray out) -> jint {
            TRACK(-3);
            int64_t both[2];
            if (!track->stream->timestamp(&both[0], &both[1])) return -3;
            env->SetLongArrayRegion(out, 0, 2, reinterpret_cast<jlong*>(both));
            return 0;
        }),
        NATIVE("native_set_loop", "(III)I", (JNIEnv* env, jobject thiz, jint from, jint to, jint times) -> jint {
            TRACK(-3);
            track->stream->loop(from, to, times);
            return 0;
        }),
        NATIVE("native_get_output_sample_rate", "(I)I", (JNIEnv*, jclass, jint) -> jint { return 48000; }),
        NATIVE("native_get_min_buff_size", "(III)I", (JNIEnv*, jclass, jint rate, jint channels, jint encoding) -> jint {
            return rate / 25 * channels * bytesPerSample(encoding);  // 40 ms
        }),
        NATIVE("native_is_direct_output_supported", "(IILjava/lang/Object;III)Z", (JNIEnv*, jclass, jint, jint, jobject, jint, jint, jint) -> jboolean { return false; }),
        NATIVE("native_attachAuxEffect", "(I)I", (JNIEnv*, jobject, jint) -> jint { return -3; }),
        NATIVE("native_setAuxEffectSendLevel", "(F)I", (JNIEnv*, jobject, jfloat) -> jint { return 0; }),
        NATIVE("native_setOutputDevice", "(I)Z", (JNIEnv*, jobject, jint device) -> jboolean { return device == 0; }),
        NATIVE("native_getRoutedDeviceIds", "()[I", (JNIEnv* env, jobject) -> jintArray { return env->NewIntArray(0); }),
        NATIVE("native_enableDeviceCallback", "()V", (JNIEnv*, jobject) {}),
        NATIVE("native_disableDeviceCallback", "()V", (JNIEnv*, jobject) {}),
        NATIVE("native_applyVolumeShaper", "(Landroid/media/VolumeShaper$Configuration;Landroid/media/VolumeShaper$Operation;)I",
               (JNIEnv*, jobject, jobject, jobject) -> jint { return -3; }),
        NATIVE("native_getVolumeShaperState", "(I)Landroid/media/VolumeShaper$State;", (JNIEnv*, jobject, jint) -> jobject { return nullptr; }),
        NATIVE("native_getPortId", "()I", (JNIEnv*, jobject) -> jint { return 0; }),
        NATIVE("native_setPlayerIId", "(I)V", (JNIEnv*, jobject, jint) {}),
        NATIVE("native_setLogSessionId", "(Ljava/lang/String;)V", (JNIEnv*, jobject, jstring) {}),
        NATIVE("native_getMetrics", "()Landroid/os/PersistableBundle;", (JNIEnv*, jobject) -> jobject { return nullptr; }),
        NATIVE("native_setStartThresholdInFrames", "(I)I", (JNIEnv* env, jobject thiz, jint) -> jint { TRACK(-3); return 1; }),
        NATIVE("native_getStartThresholdInFrames", "()I", (JNIEnv*, jobject) -> jint { return 1; }),
    };
    add(env, "android/media/AudioTrack", methods);
}

// ---- AudioRecord, ToneGenerator, AudioSystem --------------------------------------------------------------------------------------

void registerOthers(JNIEnv* env) {
    static const JNINativeMethod record[] = {
        NATIVE("native_setup", "(Ljava/lang/Object;Ljava/lang/Object;[ILjava/lang/Object;II[ILandroid/os/Parcel;JII)I",
               (JNIEnv*, jobject, jobject, jobject, jintArray, jobject, jint, jint, jintArray, jobject, jlong, jint, jint) -> jint {
            LOG(WARNING) << "this phone records no sound: the Mac's microphone stays off";
            return -19;  // ERROR_NO_INIT
        }),
        NATIVE("native_finalize", "()V", (JNIEnv*, jobject) {}),
        NATIVE("native_release", "()V", (JNIEnv*, jobject) {}),
        NATIVE("native_stop", "()V", (JNIEnv*, jobject) {}),
        NATIVE("native_get_min_buff_size", "(III)I", (JNIEnv*, jclass, jint rate, jint channels, jint encoding) -> jint {
            return rate / 25 * channels * bytesPerSample(encoding);
        }),
    };
    add(env, "android/media/AudioRecord", record);
    static const JNINativeMethod tone[] = {
        NATIVE("native_setup", "(IILjava/lang/String;)V", (JNIEnv*, jobject, jint, jint, jstring) {}),
        NATIVE("native_finalize", "()V", (JNIEnv*, jobject) {}),
        NATIVE("release", "()V", (JNIEnv*, jobject) {}),
        NATIVE("stopTone", "()V", (JNIEnv*, jobject) {}),
        NATIVE("startTone", "(II)Z", (JNIEnv*, jobject, jint, jint) -> jboolean {
            LOG(WARNING) << "this phone plays no tones";
            return false;
        }),
        NATIVE("getAudioSessionId", "()I", (JNIEnv*, jobject) -> jint { return 0; }),
    };
    add(env, "android/media/ToneGenerator", tone);
    static const JNINativeMethod system[] = {
        NATIVE("newAudioSessionId", "()I", (JNIEnv*, jclass) -> jint { return ++sessions; }),
        NATIVE("newAudioPlayerId", "()I", (JNIEnv*, jclass) -> jint { return ++players; }),
        NATIVE("newAudioRecorderId", "()I", (JNIEnv*, jclass) -> jint { return ++players; }),
        NATIVE("getPrimaryOutputSamplingRate", "()I", (JNIEnv*, jclass) -> jint { return 48000; }),
        NATIVE("getPrimaryOutputFrameCount", "()I", (JNIEnv*, jclass) -> jint { return 480; }),
        NATIVE("getOutputLatency", "(I)I", (JNIEnv*, jclass, jint) -> jint { return 30; }),
        NATIVE("isStreamActive", "(II)Z", (JNIEnv*, jclass, jint, jint) -> jboolean { return false; }),
        NATIVE("isMicrophoneMuted", "()Z", (JNIEnv*, jclass) -> jboolean { return false; }),
        NATIVE("getMasterMono", "()Z", (JNIEnv*, jclass) -> jboolean { return false; }),
        NATIVE("getMasterMute", "()Z", (JNIEnv*, jclass) -> jboolean { return false; }),
        NATIVE("isHapticPlaybackSupported", "()Z", (JNIEnv*, jclass) -> jboolean { return false; }),
        NATIVE("isUltrasoundSupported", "()Z", (JNIEnv*, jclass) -> jboolean { return false; }),
        NATIVE("setParameters", "(Ljava/lang/String;)I", (JNIEnv*, jclass, jstring) -> jint { return 0; }),
        NATIVE("getParameters", "(Ljava/lang/String;)Ljava/lang/String;", (JNIEnv* env, jclass, jstring) -> jstring { return env->NewStringUTF(""); }),
        NATIVE("native_getMaxChannelCount", "()I", (JNIEnv*, jclass) -> jint { return 8; }),
        NATIVE("native_getMaxSampleRate", "()I", (JNIEnv*, jclass) -> jint { return 192000; }),
        NATIVE("native_getMinSampleRate", "()I", (JNIEnv*, jclass) -> jint { return 4000; }),
        // No audio policy service lists ports. The lists stay empty, and both generations match.
        NATIVE("listAudioPorts", "(Ljava/util/ArrayList;[I)I", (JNIEnv* env, jclass, jobject, jintArray generation) -> jint {
            if (generation != nullptr && env->GetArrayLength(generation) > 0) {
                const jint one = 1;
                env->SetIntArrayRegion(generation, 0, 1, &one);
            }
            return 0;
        }),
        NATIVE("listAudioPatches", "(Ljava/util/ArrayList;[I)I", (JNIEnv* env, jclass, jobject, jintArray generation) -> jint {
            if (generation != nullptr && env->GetArrayLength(generation) > 0) {
                const jint one = 1;
                env->SetIntArrayRegion(generation, 0, 1, &one);
            }
            return 0;
        }),
    };
    add(env, "android/media/AudioSystem", system);
    // Port updates come from the audio service. This phone has none, so the listener is kept and never called.
    static const JNINativeMethod ports[] = {
        NATIVE("native_setup", "(Ljava/lang/Object;)V", (JNIEnv*, jobject, jobject) {}),
        NATIVE("native_finalize", "()V", (JNIEnv*, jobject) {}),
    };
    add(env, "android/media/AudioPortEventHandler", ports);
    // Apps from before AudioAttributes name a stream. Which use a stream has is what Android's own table says.
    static const JNINativeMethod strategies[] = {
        NATIVE("native_list_audio_product_strategies", "(Ljava/util/ArrayList;)I", (JNIEnv*, jclass, jobject) -> jint { return 0; }),
        NATIVE("native_get_audio_attributes_for_legacy_stream", "(ILandroid/media/AudioAttributes$Builder;)I",
               (JNIEnv* env, jclass, jint stream, jobject builder) -> jint {
            const int uses[] = {2, 13, 6, 1, 4, 5, 2, 13, 3, 1, 11, 16};  // of the streams from 0 on
            jclass type = env->GetObjectClass(builder);
            env->SetIntField(builder, env->GetFieldID(type, "mUsage", "I"), stream >= 0 && stream < 12 ? uses[stream] : 0);
            return 0;
        }),
        NATIVE("native_get_legacy_stream_for_audio_attributes", "(Landroid/media/AudioAttributes;)I",
               (JNIEnv* env, jclass, jobject attributes) -> jint {
            jclass type = env->GetObjectClass(attributes);
            switch (env->CallIntMethod(attributes, env->GetMethodID(type, "getUsage", "()I"))) {
                case 2: case 3: return 0;                        // a call
                case 4: return 4;                                // an alarm
                case 5: case 7: case 8: case 9: case 10: return 5;  // notifications
                case 6: return 2;                                // ringing
                case 11: return 10;                              // accessibility
                case 13: return 1;                               // the system's sounds
                default: return 3;                               // music
            }
        }),
    };
    add(env, "android/media/audiopolicy/AudioProductStrategy", strategies);
}

// ---- files of sound ---------------------------------------------------------------------------------------------------------------

/** A part of a file, for CoreAudio to read. */
struct Region {
    int fd;
    int64_t from, length;
};

/** The sound of a file as 16-bit samples, or nothing if the Mac does not know the file. Longer than `most` bytes is cut off. */
struct Sound {
    int rate = 0, channels = 0;
    std::vector<uint8_t> samples;
    int64_t frames() const { return channels == 0 ? 0 : samples.size() / (2 * channels); }
};

Sound decode(int fd, int64_t offset, int64_t length, size_t most) {
    const int64_t size = lseek(fd, 0, SEEK_END);
    Region region = {fd, offset, std::max<int64_t>(0, std::min(length, size - offset))};
    auto read = [](void* of, SInt64 at, UInt32 count, void* to, UInt32* done) -> OSStatus {
        const Region* r = static_cast<Region*>(of);
        const ssize_t n = pread(r->fd, to, std::max<int64_t>(0, std::min<int64_t>(count, r->length - at)), r->from + at);
        *done = n < 0 ? 0 : n;
        return n < 0 ? kAudioFileUnspecifiedError : noErr;
    };
    auto length_of = [](void* of) -> SInt64 { return static_cast<Region*>(of)->length; };
    Sound sound;
    AudioFileID file = nullptr;
    ExtAudioFileRef ext = nullptr;
    if (AudioFileOpenWithCallbacks(&region, read, nullptr, length_of, nullptr, 0, &file) != noErr) return sound;
    AudioStreamBasicDescription in = {};
    UInt32 had = sizeof in;
    if (ExtAudioFileWrapAudioFileID(file, false, &ext) == noErr && ExtAudioFileGetProperty(ext, kExtAudioFileProperty_FileDataFormat, &had, &in) == noErr) {
        AudioStreamBasicDescription out = {};
        out.mSampleRate = in.mSampleRate;
        out.mFormatID = kAudioFormatLinearPCM;
        out.mFormatFlags = kAudioFormatFlagIsPacked | kAudioFormatFlagIsSignedInteger;
        out.mChannelsPerFrame = std::min<UInt32>(in.mChannelsPerFrame, 2);
        out.mBitsPerChannel = 16;
        out.mBytesPerFrame = out.mBytesPerPacket = 2 * out.mChannelsPerFrame;
        out.mFramesPerPacket = 1;
        if (ExtAudioFileSetProperty(ext, kExtAudioFileProperty_ClientDataFormat, sizeof out, &out) == noErr) {
            std::vector<uint8_t> part(32768);
            while (sound.samples.size() < most) {
                UInt32 frames = part.size() / out.mBytesPerFrame;
                AudioBufferList list = {1, {{out.mChannelsPerFrame, static_cast<UInt32>(part.size()), part.data()}}};
                if (ExtAudioFileRead(ext, &frames, &list) != noErr || frames == 0) break;
                sound.samples.insert(sound.samples.end(), part.begin(), part.begin() + frames * out.mBytesPerFrame);
            }
            sound.rate = in.mSampleRate;
            sound.channels = out.mChannelsPerFrame;
        }
    }
    if (ext != nullptr) ExtAudioFileDispose(ext);
    AudioFileClose(file);
    return sound;
}

std::unique_ptr<Stream> streamOf(const Sound& sound, std::function<void(int)> tell) {
    auto stream = std::make_unique<Stream>(sound.rate, sound.channels, kPcm16, std::max<int64_t>(sound.frames(), 1), true, std::move(tell));
    stream->write(sound.samples.data(), sound.frames(), false);
    return stream;
}

int descriptorOf(JNIEnv* env, jobject descriptor) {
    jclass type = env->FindClass("java/io/FileDescriptor");
    return env->GetIntField(descriptor, env->GetFieldID(type, "descriptor", "I"));
}

// ---- SoundPool --------------------------------------------------------------------------------------------------------------------

struct Pool {
    std::mutex lock;
    jweak self;
    int most, lastSound = 0, lastStream = 0;
    std::map<int, std::shared_ptr<Sound>> sounds;
    struct Playing {
        std::shared_ptr<Stream> stream;
        int priority;
        bool paused = false;
    };
    std::map<int, Playing> playing;
};

std::mutex poolsLock;
std::map<jlong, std::shared_ptr<Pool>> pools;
jlong lastPool = 0;

jfieldID poolField(JNIEnv* env) { return env->GetFieldID(env->FindClass("android/media/SoundPool"), "mNativeContext", "J"); }

std::shared_ptr<Pool> poolOf(JNIEnv* env, jobject thiz) {
    const jlong id = env->GetLongField(thiz, poolField(env));
    std::lock_guard lock(poolsLock);
    const auto found = pools.find(id);
    return found == pools.end() ? nullptr : found->second;
}

#define POOL(...) \
    auto pool = poolOf(env, thiz); \
    if (pool == nullptr) return __VA_ARGS__; \
    std::lock_guard lock(pool->lock)

/** Does something with a stream that is still there. */
template <typename F>
void with(JNIEnv* env, jobject thiz, jint id, F f) {
    POOL();
    const auto found = pool->playing.find(id);
    if (found != pool->playing.end()) f(found->second);
}

void registerPool(JNIEnv* env) {
    static const JNINativeMethod methods[] = {
        NATIVE("native_setup", "(ILjava/lang/Object;Ljava/lang/String;)I", (JNIEnv* env, jobject thiz, jint most, jobject, jstring) -> jint {
            auto pool = std::make_shared<Pool>();
            pool->self = env->NewWeakGlobalRef(thiz);
            pool->most = std::max(most, 1);
            std::lock_guard lock(poolsLock);
            pools[++lastPool] = pool;
            env->SetLongField(thiz, poolField(env), lastPool);
            return 0;
        }),
        NATIVE("native_release", "()V", (JNIEnv* env, jobject thiz) {
            const jlong id = env->GetLongField(thiz, poolField(env));
            std::lock_guard lock(poolsLock);
            pools.erase(id);
        }),
        NATIVE("_load", "(Ljava/io/FileDescriptor;JJI)I", (JNIEnv* env, jobject thiz, jobject fd, jlong offset, jlong length, jint) -> jint {
            auto pool = poolOf(env, thiz);
            if (pool == nullptr) return 0;
            const int own = dup(descriptorOf(env, fd));
            int id;
            {
                std::lock_guard lock(pool->lock);
                id = ++pool->lastSound;
            }
            std::thread([pool, own, offset, length, id] {
                auto sound = std::make_shared<Sound>(decode(own, offset, length, 8 << 20));  // Android keeps about a megabyte
                close(own);
                const bool fine = !sound->samples.empty();
                JNIEnv* env = environment();
                {
                    std::lock_guard lock(pool->lock);
                    if (fine) pool->sounds[id] = sound;
                }
                if (jobject self = env->NewLocalRef(pool->self)) {
                    jclass type = env->GetObjectClass(self);
                    env->CallVoidMethod(self, env->GetMethodID(type, "postEventFromNative", "(IIILjava/lang/Object;)V"), 1 /* SAMPLE_LOADED */, id, fine ? 0 : -1, nullptr);
                    report(env);
                    env->DeleteLocalRef(type);
                    env->DeleteLocalRef(self);
                }
            }).detach();
            return id;
        }),
        NATIVE("unload", "(I)Z", (JNIEnv* env, jobject thiz, jint id) -> jboolean {
            POOL(false);
            return pool->sounds.erase(id) != 0;
        }),
        NATIVE("_play", "(IFFIIFI)I", (JNIEnv* env, jobject thiz, jint soundId, jfloat left, jfloat right, jint priority, jint loop, jfloat rate, jint) -> jint {
            POOL(0);
            const auto sound = pool->sounds.find(soundId);
            if (sound == pool->sounds.end()) return 0;
            for (auto it = pool->playing.begin(); it != pool->playing.end();) {
                it = it->second.stream->played() >= it->second.stream->written() && loop == 0 ? pool->playing.erase(it) : std::next(it);
            }
            if (static_cast<int>(pool->playing.size()) >= pool->most) {
                auto lowest = std::min_element(pool->playing.begin(), pool->playing.end(),
                                               [](const auto& a, const auto& b) { return a.second.priority < b.second.priority; });
                if (lowest->second.priority > priority) return 0;
                pool->playing.erase(lowest);
            }
            std::shared_ptr<Stream> stream = streamOf(*sound->second, [](int) {});
            stream->loop(0, sound->second->frames(), loop);
            stream->volume(left, right);
            stream->tune(rate, rate);
            stream->play();
            pool->playing[++pool->lastStream] = {stream, priority};
            return pool->lastStream;
        }),
        NATIVE("pause", "(I)V", (JNIEnv* env, jobject thiz, jint id) { with(env, thiz, id, [](auto& p) { p.stream->pause(); p.paused = true; }); }),
        NATIVE("resume", "(I)V", (JNIEnv* env, jobject thiz, jint id) { with(env, thiz, id, [](auto& p) { p.stream->play(); p.paused = false; }); }),
        NATIVE("autoPause", "()V", (JNIEnv* env, jobject thiz) {
            POOL();
            for (auto& [id, p] : pool->playing) p.stream->pause();
        }),
        NATIVE("autoResume", "()V", (JNIEnv* env, jobject thiz) {
            POOL();
            for (auto& [id, p] : pool->playing) if (!p.paused) p.stream->play();
        }),
        NATIVE("stop", "(I)V", (JNIEnv* env, jobject thiz, jint id) {
            POOL();
            pool->playing.erase(id);
        }),
        NATIVE("_setVolume", "(IFF)V", (JNIEnv* env, jobject thiz, jint id, jfloat l, jfloat r) { with(env, thiz, id, [&](auto& p) { p.stream->volume(l, r); }); }),
        NATIVE("setRate", "(IF)V", (JNIEnv* env, jobject thiz, jint id, jfloat rate) { with(env, thiz, id, [&](auto& p) { p.stream->tune(rate, rate); }); }),
        NATIVE("setLoop", "(II)V", (JNIEnv* env, jobject thiz, jint id, jint times) {
            with(env, thiz, id, [&](auto& p) { p.stream->loop(0, p.stream->written(), times); });
        }),
        NATIVE("setPriority", "(II)V", (JNIEnv* env, jobject thiz, jint id, jint priority) { with(env, thiz, id, [&](auto& p) { p.priority = priority; }); }),
        NATIVE("_mute", "(Z)V", (JNIEnv*, jobject, jboolean) {}),
    };
    add(env, "android/media/SoundPool", methods);
}

// ---- MediaPlayer, for files of sound ------------------------------------------------------------------------------------------------

// What MediaPlayer's handler knows the events by
constexpr int kPrepared = 1, kComplete = 2, kSought = 4, kStarted = 6, kPaused = 7, kStopped = 8, kFailed = 100;

struct Player {
    std::mutex lock;
    jobject weak = nullptr;  // global, of the WeakReference
    int fd = -1;
    int64_t offset = 0, length = 0;
    std::shared_ptr<Stream> stream;
    bool looping = false, stopped = false;
    float left = 1, right = 1;
    int session = 0;

    ~Player() {
        if (fd >= 0) close(fd);
    }

    void tell(int what, int a = 0) {
        JNIEnv* env = environment();
        jclass type = env->FindClass("android/media/MediaPlayer");
        env->CallStaticVoidMethod(type, env->GetStaticMethodID(type, "postEventFromNative", "(Ljava/lang/Object;IIILjava/lang/Object;)V"), weak, what, a, 0, nullptr);
        report(env);
        env->DeleteLocalRef(type);
    }
};

std::mutex playersLock;
std::map<jlong, std::shared_ptr<Player>> mediaPlayers;
jlong lastPlayer = 0;

jfieldID playerField(JNIEnv* env) { return env->GetFieldID(env->FindClass("android/media/MediaPlayer"), "mNativeContext", "J"); }

std::shared_ptr<Player> playerOf(JNIEnv* env, jobject thiz) {
    const jlong id = env->GetLongField(thiz, playerField(env));
    std::lock_guard lock(playersLock);
    const auto found = mediaPlayers.find(id);
    return found == mediaPlayers.end() ? nullptr : found->second;
}

#define PLAYER(...) \
    auto player = playerOf(env, thiz); \
    if (player == nullptr) { \
        toss(env, "java/lang/IllegalStateException", "the player is released"); \
        return __VA_ARGS__; \
    } \
    std::lock_guard lock(player->lock)

#define PREPARED(...) \
    PLAYER(__VA_ARGS__); \
    if (player->stream == nullptr || player->stopped) { \
        toss(env, "java/lang/IllegalStateException", "the player is not prepared"); \
        return __VA_ARGS__; \
    }

void source(JNIEnv* env, jobject thiz, int fd, int64_t offset, int64_t length) {
    PLAYER();
    if (player->fd >= 0 || player->stream != nullptr) {
        toss(env, "java/lang/IllegalStateException", "the player has a file already");
        return;
    }
    player->fd = dup(fd);
    player->offset = offset;
    player->length = length;
}

/** Reads the whole file: false if the Mac does not know it. */
bool prepare(const std::shared_ptr<Player>& player) {
    std::lock_guard lock(player->lock);
    if (player->stopped) {
        player->stopped = false;
        player->stream->seek(0);
        return true;
    }
    Sound sound = decode(player->fd, player->offset, player->length, 256 << 20);
    if (sound.samples.empty()) return false;
    std::weak_ptr<Player> weak = player;
    player->stream = streamOf(sound, [weak](int what) {
        auto player = weak.lock();
        if (player == nullptr || what != Stream::kEnd) return;
        {
            std::lock_guard lock(player->lock);
            if (player->looping) return;
        }
        player->stream->pause();
        player->tell(kComplete);
    });
    player->stream->volume(player->left, player->right);
    if (player->looping) player->stream->loop(0, player->stream->written(), -1);
    return true;
}

void drop(JNIEnv* env, jobject thiz) {
    const jlong id = env->GetLongField(thiz, playerField(env));
    env->SetLongField(thiz, playerField(env), 0);
    std::lock_guard lock(playersLock);
    const auto found = mediaPlayers.find(id);
    if (found == mediaPlayers.end()) return;
    std::lock_guard own(found->second->lock);
    found->second->stream.reset();
    env->DeleteGlobalRef(found->second->weak);
    mediaPlayers.erase(found);
}

jint msOf(const Player& player, int64_t frames) { return static_cast<jint>(frames * 1000 / player.stream->rate); }

void registerPlayer(JNIEnv* env) {
    static const JNINativeMethod methods[] = {
        NATIVE("native_init", "()V", (JNIEnv*, jclass) {}),
        NATIVE("native_setup", "(Ljava/lang/Object;Landroid/os/Parcel;I)V", (JNIEnv* env, jobject thiz, jobject weak, jobject, jint session) {
            auto player = std::make_shared<Player>();
            player->weak = env->NewGlobalRef(weak);
            player->session = session != 0 ? session : ++sessions;
            std::lock_guard lock(playersLock);
            mediaPlayers[++lastPlayer] = player;
            env->SetLongField(thiz, playerField(env), lastPlayer);
        }),
        {"native_finalize", "()V", reinterpret_cast<void*>(drop)},
        {"_release", "()V", reinterpret_cast<void*>(drop)},
        NATIVE("_reset", "()V", (JNIEnv* env, jobject thiz) {
            PLAYER();
            player->stream.reset();
            if (player->fd >= 0) close(player->fd);
            player->fd = -1;
            player->looping = player->stopped = false;
            player->left = player->right = 1;
        }),
        NATIVE("_setDataSource", "(Ljava/io/FileDescriptor;JJ)V", (JNIEnv* env, jobject thiz, jobject fd, jlong offset, jlong length) {
            source(env, thiz, descriptorOf(env, fd), offset, length);
        }),
        NATIVE("_setDataSource", "(Landroid/media/MediaDataSource;)V", (JNIEnv* env, jobject, jobject) {
            toss(env, "java/io/IOException", "this phone plays no sound of a MediaDataSource");
        }),
        NATIVE("nativeSetDataSource", "(Landroid/os/IBinder;Ljava/lang/String;[Ljava/lang/String;[Ljava/lang/String;)V",
               (JNIEnv* env, jobject thiz, jobject, jstring path, jobjectArray, jobjectArray) {
            const char* chars = env->GetStringUTFChars(path, nullptr);
            const int fd = open(strncmp(chars, "file://", 7) == 0 ? chars + 7 : chars, O_RDONLY);
            env->ReleaseStringUTFChars(path, chars);
            if (fd < 0) {
                toss(env, "java/io/IOException", "setDataSource failed");
                return;
            }
            source(env, thiz, fd, 0, INT64_MAX);
            close(fd);
        }),
        NATIVE("_prepare", "(Landroid/os/Parcel;)I", (JNIEnv* env, jobject thiz, jobject) -> jint {
            auto player = playerOf(env, thiz);
            if (player == nullptr || (player->fd < 0 && !player->stopped)) {
                toss(env, "java/lang/IllegalStateException", "the player has no file");
                return 0;
            }
            if (!prepare(player)) {
                toss(env, "java/io/IOException", "Prepare failed.: status=0x1");
                return 0;
            }
            player->tell(kPrepared);
            return 0;
        }),
        NATIVE("_prepareAsync", "(Landroid/os/Parcel;)I", (JNIEnv* env, jobject thiz, jobject) -> jint {
            auto player = playerOf(env, thiz);
            if (player == nullptr || (player->fd < 0 && !player->stopped)) {
                toss(env, "java/lang/IllegalStateException", "the player has no file");
                return 0;
            }
            std::thread([player] {
                if (prepare(player)) player->tell(kPrepared);
                else player->tell(kFailed, 1);
            }).detach();
            return 0;
        }),
        NATIVE("_start", "()V", (JNIEnv* env, jobject thiz) {
            PREPARED();
            if (player->stream->state() == Stream::kPlaying) return;
            if (player->stream->played() >= player->stream->written()) player->stream->seek(0);
            player->stream->play();
            player->tell(kStarted);
        }),
        NATIVE("_pause", "()V", (JNIEnv* env, jobject thiz) {
            PREPARED();
            player->stream->pause();
            player->tell(kPaused);
        }),
        NATIVE("_stop", "()V", (JNIEnv* env, jobject thiz) {
            PREPARED();
            player->stream->pause();
            player->stopped = true;
            player->tell(kStopped);
        }),
        NATIVE("_seekTo", "(JI)V", (JNIEnv* env, jobject thiz, jlong ms, jint) {
            PREPARED();
            player->stream->seek(std::clamp<int64_t>(ms * player->stream->rate / 1000, 0, player->stream->written()));
            player->tell(kSought);
        }),
        NATIVE("getCurrentPosition", "()I", (JNIEnv* env, jobject thiz) -> jint {
            PLAYER(0);
            return player->stream == nullptr ? 0 : msOf(*player, player->stream->played() % (player->stream->written() + 1));
        }),
        NATIVE("getDuration", "()I", (JNIEnv* env, jobject thiz) -> jint {
            PLAYER(0);
            return player->stream == nullptr ? -1 : msOf(*player, player->stream->written());
        }),
        NATIVE("isPlaying", "()Z", (JNIEnv* env, jobject thiz) -> jboolean {
            PLAYER(false);
            return player->stream != nullptr && player->stream->state() == Stream::kPlaying;
        }),
        NATIVE("setLooping", "(Z)V", (JNIEnv* env, jobject thiz, jboolean looping) {
            PLAYER();
            player->looping = looping;
            if (player->stream != nullptr) player->stream->loop(0, player->stream->written(), looping ? -1 : 0);
        }),
        NATIVE("isLooping", "()Z", (JNIEnv* env, jobject thiz) -> jboolean {
            PLAYER(false);
            return player->looping;
        }),
        NATIVE("_setVolume", "(FF)V", (JNIEnv* env, jobject thiz, jfloat l, jfloat r) {
            PLAYER();
            player->left = l;
            player->right = r;
            if (player->stream != nullptr) player->stream->volume(l, r);
        }),
        NATIVE("getVideoWidth", "()I", (JNIEnv*, jobject) -> jint { return 0; }),
        NATIVE("getVideoHeight", "()I", (JNIEnv*, jobject) -> jint { return 0; }),
        NATIVE("getAudioSessionId", "()I", (JNIEnv* env, jobject thiz) -> jint {
            PLAYER(0);
            return player->session;
        }),
        NATIVE("native_setAudioSessionId", "(I)V", (JNIEnv* env, jobject thiz, jint session) {
            PLAYER();
            player->session = session;
        }),
        NATIVE("native_enableDeviceCallback", "(Z)V", (JNIEnv*, jobject, jboolean) {}),
        NATIVE("native_getRoutedDeviceIds", "()[I", (JNIEnv* env, jobject) -> jintArray { return env->NewIntArray(0); }),
        NATIVE("native_setOutputDevice", "(I)Z", (JNIEnv*, jobject, jint device) -> jboolean { return device == 0; }),
        NATIVE("native_getMetrics", "()Landroid/os/PersistableBundle;", (JNIEnv*, jobject) -> jobject { return nullptr; }),
        NATIVE("native_applyVolumeShaper", "(Landroid/media/VolumeShaper$Configuration;Landroid/media/VolumeShaper$Operation;)I",
               (JNIEnv*, jobject, jobject, jobject) -> jint { return -3; }),
        NATIVE("_releaseDrm", "()V", (JNIEnv*, jobject) {}),
        NATIVE("_getAudioStreamType", "()I", (JNIEnv*, jobject) -> jint { return 3; }),
        NATIVE("_setAudioStreamType", "(I)V", (JNIEnv*, jobject, jint) {}),
        NATIVE("_setVideoSurface", "(Landroid/view/Surface;)V", (JNIEnv*, jobject, jobject) {}),
        NATIVE("_setAuxEffectSendLevel", "(F)V", (JNIEnv*, jobject, jfloat) {}),
        NATIVE("attachAuxEffect", "(I)V", (JNIEnv*, jobject, jint) {}),
        NATIVE("_notifyAt", "(J)V", (JNIEnv*, jobject, jlong) {}),
        NATIVE("setParameter", "(ILandroid/os/Parcel;)Z", (JNIEnv*, jobject, jint, jobject) -> jboolean { return false; }),
        NATIVE("setNextMediaPlayer", "(Landroid/media/MediaPlayer;)V", (JNIEnv*, jobject, jobject) {}),
        // What asks here is getTrackInfo(), also from within prepare(): a file of sound has no tracks of subtitles to tell of
        NATIVE("native_invoke", "(Landroid/os/Parcel;Landroid/os/Parcel;)I", (JNIEnv* env, jobject, jobject, jobject reply) -> jint {
            jclass type = env->GetObjectClass(reply);
            env->CallVoidMethod(reply, env->GetMethodID(type, "writeInt", "(I)V"), 0);
            return 0;
        }),
        NATIVE("native_setMetadataFilter", "(Landroid/os/Parcel;)I", (JNIEnv*, jobject, jobject) -> jint { return 0; }),
        NATIVE("native_getMetadata", "(ZZLandroid/os/Parcel;)Z", (JNIEnv*, jobject, jboolean, jboolean, jobject) -> jboolean { return false; }),
    };
    add(env, "android/media/MediaPlayer", methods);
}

}  // namespace

void registerSound(JNIEnv* env) {
    registerTrack(env);
    registerOthers(env);
    registerPool(env);
    registerPlayer(env);
}

}  // namespace capmedia
