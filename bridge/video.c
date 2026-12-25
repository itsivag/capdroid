// The Mac's video decoders (VideoToolbox) for Codec.java, and the way of a decoded picture to an Android surface.
#include <Accelerate/Accelerate.h>
#include <VideoToolbox/VideoToolbox.h>
#include <dlfcn.h>
#include <stdlib.h>
#include <string.h>
#include "video.h"

enum { MOST_SETS = 32, HEADER = 4 };
struct set { uint8_t *bytes; size_t n; int kind; }; // a parameter set: how the pictures after it are made
struct decoder {
    int hevc, sets, reorder;
    struct set set[MOST_SETS];
    CMVideoFormatDescriptionRef format;
    VTDecompressionSessionRef session;
};

// Parameter sets, as in the standards H.264 (7.3.2.1) and H.265 (7.3.2.2)

struct bits { const uint8_t *at, *end; int zeros, left; uint8_t now; };
static int bit(struct bits *b) {
    if (!b->left) {
        if (b->at < b->end && b->zeros >= 2 && *b->at == 3) { b->at++; b->zeros = 0; } // put in so that no start code appears by chance
        b->now = b->at < b->end ? *b->at : 0;
        b->at++;
        b->zeros = b->now ? 0 : b->zeros + 1;
        b->left = 8;
    }
    return b->now >> --b->left & 1;
}
static uint32_t some(struct bits *b, int n) { uint32_t v = 0; while (n--) v = v << 1 | bit(b); return v; }
static uint32_t ue(struct bits *b) {
    int n = 0;
    while (!bit(b)) if (++n > 31 || b->at > b->end) return 0;
    return (1u << n) - 1 + some(b, n);
}
static int32_t se(struct bits *b) { uint32_t v = ue(b); return v & 1 ? (v + 1) / 2 : -(int32_t)(v / 2); }

static void skipHrd(struct bits *b) {
    uint32_t n = ue(b);
    some(b, 8);
    for (uint32_t i = 0; i <= n && i < 32; i++) { ue(b); ue(b); bit(b); }
    some(b, 20);
}

/** How many pictures can come before one that is shown earlier: so many have to wait. */
static int reorderAvc(const uint8_t *p, size_t n) {
    struct bits b = {p + 1, p + n};
    int profile = some(&b, 8), limits = some(&b, 8), level = some(&b, 8), chroma = 1;
    ue(&b);
    if (profile == 100 || profile == 110 || profile == 122 || profile == 244 || profile == 44 || profile == 83 || profile == 86 || profile == 118 || profile == 128) {
        if ((chroma = ue(&b)) == 3) bit(&b);
        ue(&b); ue(&b); bit(&b);
        if (bit(&b)) for (int i = 0; i < (chroma == 3 ? 12 : 8); i++) if (bit(&b)) {
            for (int j = 0, last = 8, next = 8; j < (i < 6 ? 16 : 64); j++) {
                if (next) next = (last + se(&b) + 256) % 256;
                if (next) last = next;
            }
        }
    }
    ue(&b);
    uint32_t order = ue(&b);
    if (order == 0) ue(&b);
    else if (order == 1) { bit(&b); se(&b); se(&b); for (uint32_t i = ue(&b); i > 0 && i < 256; i--) se(&b); }
    uint32_t references = ue(&b);
    bit(&b);
    uint32_t w = ue(&b) + 1, h = ue(&b) + 1, frames = bit(&b);
    if (!frames) { h *= 2; bit(&b); }
    bit(&b);
    if (bit(&b)) { ue(&b); ue(&b); ue(&b); ue(&b); }
    if (bit(&b)) { // VUI
        if (bit(&b) && some(&b, 8) == 255) some(&b, 32);
        if (bit(&b)) bit(&b);
        if (bit(&b)) { some(&b, 4); if (bit(&b)) some(&b, 24); }
        if (bit(&b)) { ue(&b); ue(&b); }
        if (bit(&b)) { some(&b, 32); some(&b, 32); bit(&b); }
        int nal = bit(&b); if (nal) skipHrd(&b);
        int vcl = bit(&b); if (vcl) skipHrd(&b);
        if (nal || vcl) bit(&b);
        bit(&b);
        if (bit(&b)) { // what the picture is made from
            bit(&b); ue(&b); ue(&b); ue(&b); ue(&b);
            uint32_t reorder = ue(&b);
            if (b.at <= b.end + 1 && reorder <= 16) return reorder;
        }
    }
    if (order == 2 || profile == 66 || (limits & 16 && (profile == 44 || profile == 86 || profile == 100 || profile == 110 || profile == 122 || profile == 244)) || !references) return 0;
    static const struct { int level, most; } room[] = { // table A-1: MaxDpbMbs
        {10, 396}, {11, 900}, {12, 2376}, {13, 2376}, {20, 2376}, {21, 4752}, {22, 8100}, {30, 8100}, {31, 18000}, {32, 20480},
        {40, 32768}, {41, 32768}, {42, 34816}, {50, 110400}, {51, 184320}, {52, 184320}, {60, 696320}, {61, 696320}, {62, 696320}};
    int most = 396;
    for (size_t i = 0; i < sizeof room / sizeof *room; i++) if (room[i].level <= level) most = room[i].most;
    uint64_t size = (uint64_t)w * h;
    uint64_t fit = size ? most / size : 1;
    return fit > 16 ? 16 : fit < 1 ? 1 : (int)fit;
}

static int reorderHevc(const uint8_t *p, size_t n) {
    struct bits b = {p + 2, p + n};
    some(&b, 4);
    int layers = some(&b, 3), profile[8] = {0}, level[8] = {0};
    bit(&b);
    some(&b, 32); some(&b, 32); some(&b, 32);
    for (int i = 0; i < layers; i++) { profile[i] = bit(&b); level[i] = bit(&b); }
    if (layers) for (int i = layers; i < 8; i++) some(&b, 2);
    for (int i = 0; i < layers; i++) { if (profile[i]) { some(&b, 32); some(&b, 32); some(&b, 24); } if (level[i]) some(&b, 8); }
    ue(&b);
    if (ue(&b) == 3) bit(&b);
    ue(&b); ue(&b);
    if (bit(&b)) { ue(&b); ue(&b); ue(&b); ue(&b); }
    ue(&b); ue(&b); ue(&b);
    uint32_t reorder = 0;
    for (int i = bit(&b) ? 0 : layers; i <= layers; i++) { ue(&b); reorder = ue(&b); ue(&b); }
    return b.at > b.end + 1 || reorder > 16 ? 4 : reorder;
}

// Decoding

static void closeSession(struct decoder *d) {
    if (d->session) { VTDecompressionSessionInvalidate(d->session); CFRelease(d->session); }
    d->session = NULL;
}

static void decoded(void *decoder, void *picture, OSStatus status, VTDecodeInfoFlags flags, CVImageBufferRef image, CMTime time, CMTime length) {
    if (!status && image) *(CVImageBufferRef *)picture = (CVImageBufferRef)CFRetain(image);
}

static CFNumberRef number(int n) { return CFNumberCreate(NULL, kCFNumberIntType, &n); }

/** Makes a decoder for the parameter sets that came. The old one goes on if it can take the new pictures. */
static OSStatus prepare(struct decoder *d) {
    const uint8_t *at[MOST_SETS];
    size_t sizes[MOST_SETS];
    int kinds = 0;
    for (int i = 0; i < d->sets; i++) { at[i] = d->set[i].bytes; sizes[i] = d->set[i].n; kinds |= 1 << d->set[i].kind; }
    if (kinds != (d->hevc ? 7 : 6)) return 0; // some are still to come
    CMVideoFormatDescriptionRef format = NULL;
    OSStatus e = d->hevc ? CMVideoFormatDescriptionCreateFromHEVCParameterSets(NULL, d->sets, at, sizes, HEADER, NULL, &format)
                         : CMVideoFormatDescriptionCreateFromH264ParameterSets(NULL, d->sets, at, sizes, HEADER, &format);
    if (e) return e;
    if (d->format) CFRelease(d->format);
    d->format = format;
    for (int i = 0; i < d->sets; i++) if (d->set[i].kind == 1) d->reorder = d->hevc ? reorderHevc(at[i], sizes[i]) : reorderAvc(at[i], sizes[i]);
    if (d->session && VTDecompressionSessionCanAcceptFormatDescription(d->session, format)) return 0;
    closeSession(d);
    CFNumberRef formats[] = {number(kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange), number(kCVPixelFormatType_420YpCbCr8BiPlanarFullRange)};
    CFArrayRef either = CFArrayCreate(NULL, (const void **)formats, 2, &kCFTypeArrayCallBacks);
    CFDictionaryRef none = CFDictionaryCreate(NULL, NULL, NULL, 0, &kCFTypeDictionaryKeyCallBacks, &kCFTypeDictionaryValueCallBacks);
    const void *keys[] = {kCVPixelBufferPixelFormatTypeKey, kCVPixelBufferIOSurfacePropertiesKey}, *values[] = {either, none};
    CFDictionaryRef wish = CFDictionaryCreate(NULL, keys, values, 2, &kCFTypeDictionaryKeyCallBacks, &kCFTypeDictionaryValueCallBacks);
    VTDecompressionOutputCallbackRecord to = {decoded, d};
    e = VTDecompressionSessionCreate(NULL, format, NULL, wish, &to, &d->session);
    CFRelease(formats[0]); CFRelease(formats[1]); CFRelease(either); CFRelease(none); CFRelease(wish);
    if (e) d->session = NULL;
    else VTSessionSetProperty(d->session, kVTDecompressionPropertyKey_RealTime, kCFBooleanTrue);
    return e;
}

/** Keeps a parameter set. Returns 1 if it is new or different: one with the same number takes the old one's place. */
static int keep(struct decoder *d, const uint8_t *p, size_t n, int kind) {
    struct bits b = {p + (d->hevc ? 2 : 1), p + n};
    if (kind == 1) { // the number of this one comes later
        if (!d->hevc) some(&b, 24);
        else b.at = b.end;  // hard to reach, and there is only one in practice
    }
    uint32_t id = kind == 0 ? some(&b, 4) : kind == 1 && d->hevc ? 0 : ue(&b);
    for (int i = 0; i < d->sets; i++) {
        struct bits o = {d->set[i].bytes + (d->hevc ? 2 : 1), d->set[i].bytes + d->set[i].n};
        if (d->set[i].kind != kind) continue;
        if (kind == 1 && !d->hevc) some(&o, 24);
        uint32_t other = kind == 0 ? some(&o, 4) : kind == 1 && d->hevc ? 0 : ue(&o);
        if (other != id) continue;
        if (d->set[i].n == n && !memcmp(d->set[i].bytes, p, n)) return 0;
        free(d->set[i].bytes);
        d->set[i].bytes = memcpy(malloc(n), p, n);
        d->set[i].n = n;
        return 1;
    }
    if (d->sets == MOST_SETS) return 0;
    int at = d->sets++;     // VPS, SPS and PPS in this order
    for (; at > 0 && d->set[at - 1].kind > kind; at--) d->set[at] = d->set[at - 1];
    d->set[at] = (struct set){memcpy(malloc(n), p, n), n, kind};
    return 1;
}

static jlong openDecoder(JNIEnv *env, jclass c, jboolean hevc) {
    struct decoder *d = calloc(1, sizeof *d);
    d->hevc = hevc;
    return (jlong)d;
}

static void closeDecoder(JNIEnv *env, jclass c, jlong decoder) {
    struct decoder *d = (struct decoder *)decoder;
    closeSession(d);
    if (d->format) CFRelease(d->format);
    for (int i = 0; i < d->sets; i++) free(d->set[i].bytes);
    free(d);
}

enum { PICTURE, REORDER, FRESH, HAS };  // what decode() says: a picture or 0, how many wait, whether it starts anew, whether there was one
/** Decodes what an app put into one buffer: parameter sets, a picture, or both, each after a start code. Returns 0 or VideoToolbox's error. */
static jint decode(JNIEnv *env, jclass c, jlong decoder, jobject buffer, jint from, jint n, jlongArray result) {
    struct decoder *d = (struct decoder *)decoder;
    const uint8_t *in = (const uint8_t *)(*env)->GetDirectBufferAddress(env, buffer) + from, *end = in + n, *p = in;
    uint8_t *out = malloc((size_t)n * 4 / 3 + 16), *to = out;   // a start code of 3 bytes becomes a length of 4
    CVImageBufferRef picture = NULL;
    int changed = 0, fresh = 0, slices = 0;
    OSStatus e = 0;
    while (p + 3 <= end && !(p[0] == 0 && p[1] == 0 && p[2] == 1)) p++;
    for (p += 3; p < end;) {
        const uint8_t *next = p;
        while (next + 3 <= end) {   // to the next start code
            const uint8_t *one = memchr(next + 2, 1, end - next - 2);
            if (!one) { next = end; break; }
            next = one - 2;
            if (!next[0] && !next[1]) break;
            next++;
        }
        if (next + 3 > end) next = end;
        const uint8_t *last = next;
        while (last > p && !last[-1]) last--;
        size_t size = last - p;
        if (size > (size_t)d->hevc) {
            int type = d->hevc ? p[0] >> 1 & 63 : p[0] & 31;
            int kind = d->hevc ? type - 32 : type - 6;  // 0 for a VPS, 1 for an SPS, 2 for a PPS
            if (kind >= (d->hevc ? 0 : 1) && kind <= 2) {
                changed |= keep(d, p, size, kind);
            } else {
                int slice = d->hevc ? type < 32 : type >= 1 && type <= 5;
                slices |= slice;
                if (slice && (d->hevc ? type >= 16 && type <= 20 : type == 5)) fresh = 1;
                uint32_t length = CFSwapInt32HostToBig((uint32_t)size);
                memcpy(to, &length, HEADER);
                memcpy(to + HEADER, p, size);
                to += HEADER + size;
            }
        }
        p = next + 3;
    }
    if (changed || (slices && !d->session)) e = prepare(d);
    if (!e && slices && d->session) {
        CMBlockBufferRef block = NULL;
        CMSampleBufferRef sample = NULL;
        size_t size = to - out;
        e = CMBlockBufferCreateWithMemoryBlock(NULL, out, size, kCFAllocatorNull, NULL, 0, size, 0, &block);
        if (!e) e = CMSampleBufferCreateReady(NULL, block, d->format, 1, 0, NULL, 1, &size, &sample);
        // Without flags, the picture is there on return.
        if (!e) e = VTDecompressionSessionDecodeFrame(d->session, sample, 0, &picture, NULL);
        if (sample) CFRelease(sample);
        if (block) CFRelease(block);
        if (e == kVTInvalidSessionErr) closeSession(d); // the decoder is gone, for example after sleep: the next key frame gets a new one
    }
    free(out);
    jlong said[] = {(jlong)picture, d->reorder, fresh, slices};
    (*env)->SetLongArrayRegion(env, result, 0, 4, said);
    return e;
}

// Pictures

static CVPixelBufferRef imageOf(jlong picture) { return (CVPixelBufferRef)picture; }
static void drop(JNIEnv *env, jclass c, jlong picture) { CVPixelBufferRelease(imageOf(picture)); }

struct view { int x, y, w, h; };
/** The part of a picture that is to be seen: the rest only fills up whole blocks. */
static struct view seen(CVPixelBufferRef image) {
    int w = (int)CVPixelBufferGetWidth(image), h = (int)CVPixelBufferGetHeight(image);
    CGRect r = CVImageBufferGetCleanRect(image);
    struct view v = {(int)r.origin.x & ~1, 0, (int)r.size.width, (int)r.size.height};
    v.y = CVImageBufferIsFlipped(image) ? (int)r.origin.y & ~1 : (int)(h - r.origin.y - r.size.height) & ~1;
    if (v.x < 0 || v.y < 0 || v.w < 1 || v.h < 1 || v.x + v.w > w || v.y + v.h > h) v = (struct view){0, 0, w, h};
    return v;
}

static int code(CVPixelBufferRef image, CFStringRef key, int (*of)(CFStringRef)) {
    CFTypeRef value = CVBufferCopyAttachment(image, key, NULL);
    int is = value && CFGetTypeID(value) == CFStringGetTypeID() ? of(value) : 0;
    if (value) CFRelease(value);
    return is;
}
/** Width, height, and the matrix, transfer and primaries as numbers of the H.264 standard (0 if unknown), and whether black is 0. */
static void describe(JNIEnv *env, jclass c, jlong picture, jintArray result) {
    CVPixelBufferRef image = imageOf(picture);
    struct view v = seen(image);
    jint all[] = {v.w, v.h, code(image, kCVImageBufferYCbCrMatrixKey, CVYCbCrMatrixGetIntegerCodePointForString),
                  code(image, kCVImageBufferTransferFunctionKey, CVTransferFunctionGetIntegerCodePointForString),
                  code(image, kCVImageBufferColorPrimariesKey, CVColorPrimariesGetIntegerCodePointForString),
                  CVPixelBufferGetPixelFormatType(image) == kCVPixelFormatType_420YpCbCr8BiPlanarFullRange};
    (*env)->SetIntArrayRegion(env, result, 0, 6, all);
}

/** Copies a picture as YUV: all of Y, and then U and V in turns, or first all of U and then all of V. */
static void copy(JNIEnv *env, jclass c, jlong picture, jobject buffer, jint stride, jint lines, jboolean planar) {
    CVPixelBufferRef image = imageOf(picture);
    uint8_t *to = (*env)->GetDirectBufferAddress(env, buffer);
    struct view v = seen(image);
    if (CVPixelBufferLockBaseAddress(image, kCVPixelBufferLock_ReadOnly)) return;
    const uint8_t *y = CVPixelBufferGetBaseAddressOfPlane(image, 0), *uv = CVPixelBufferGetBaseAddressOfPlane(image, 1);
    size_t ys = CVPixelBufferGetBytesPerRowOfPlane(image, 0), uvs = CVPixelBufferGetBytesPerRowOfPlane(image, 1);
    int cw = (v.w + 1) / 2, ch = (v.h + 1) / 2;
    for (int j = 0; j < v.h; j++) memcpy(to + j * (size_t)stride, y + (v.y + j) * ys + v.x, v.w);
    to += (size_t)stride * lines;
    uv += v.y / 2 * uvs + v.x;
    if (planar) {
        uint8_t *second = to + (size_t)stride / 2 * (lines / 2);
        for (int j = 0; j < ch; j++) for (int i = 0; i < cw; i++) {
            to[j * (stride / 2) + i] = uv[j * uvs + 2 * i];
            second[j * (stride / 2) + i] = uv[j * uvs + 2 * i + 1];
        }
    } else {
        for (int j = 0; j < ch; j++) memcpy(to + j * (size_t)stride, uv + j * uvs, 2 * cw);
    }
    CVPixelBufferUnlockBaseAddress(image, kCVPixelBufferLock_ReadOnly);
}

enum { BT709 = 1, BT2020 = 9 };
/** Turns a picture into pixels with four bytes, in the order of `map`. */
static vImage_Error paint(CVPixelBufferRef image, struct view v, int matrix, const vImage_Buffer *to, const uint8_t map[4]) {
    static const vImage_YpCbCrToARGBMatrix wide = {1, 1.4746f, -0.571353f, -0.164553f, 1.8814f};
    int full = CVPixelBufferGetPixelFormatType(image) == kCVPixelFormatType_420YpCbCr8BiPlanarFullRange;
    vImage_YpCbCrPixelRange range = full ? (vImage_YpCbCrPixelRange){0, 128, 255, 255, 255, 1, 255, 0} : (vImage_YpCbCrPixelRange){16, 128, 235, 240, 255, 0, 255, 1};
    vImage_YpCbCrToARGB how;
    vImage_Error e = vImageConvert_YpCbCrToARGB_GenerateConversion(matrix == BT709 ? kvImage_YpCbCrToARGBMatrix_ITU_R_709_2 : matrix == BT2020 ? &wide : kvImage_YpCbCrToARGBMatrix_ITU_R_601_4,
        &range, &how, kvImage420Yp8_CbCr8, kvImageARGB8888, kvImageNoFlags);
    if (e || CVPixelBufferLockBaseAddress(image, kCVPixelBufferLock_ReadOnly)) return e ? e : kvImageInternalError;
    size_t ys = CVPixelBufferGetBytesPerRowOfPlane(image, 0), uvs = CVPixelBufferGetBytesPerRowOfPlane(image, 1);
    vImage_Buffer y = {(uint8_t *)CVPixelBufferGetBaseAddressOfPlane(image, 0) + v.y * ys + v.x, v.h, v.w, ys};
    vImage_Buffer uv = {(uint8_t *)CVPixelBufferGetBaseAddressOfPlane(image, 1) + v.y / 2 * uvs + v.x, (v.h + 1) / 2, (v.w + 1) / 2, uvs};
    e = vImageConvert_420Yp8_CbCr8ToARGB8888(&y, &uv, to, &how, map, 255, kvImageNoFlags);
    CVPixelBufferUnlockBaseAddress(image, kCVPixelBufferLock_ReadOnly);
    return e;
}

// Surfaces

/** Android's ANativeWindow, as in system/window.h. */
struct window {
    int magic, version; void *reserved[4], *incRef, *decRef;
    uint32_t flags; int minSwap, maxSwap; float xdpi, ydpi; intptr_t oem[4];
    void *setSwapInterval, *oldDequeue, *oldLock, *oldQueue;
    int (*query)(const struct window *, int what, int *value);
    int (*perform)(struct window *, int what, ...);
};
enum { DEFAULT_WIDTH = 6, DEFAULT_HEIGHT = 7, SET_DIMENSIONS = 8, SET_FORMAT = 9, SET_TIME = 7, LOCK = 11, UNLOCK_AND_POST = 12, RGBA = 1 };
struct pixels { int32_t w, h, stride, format; uint8_t *bits; uint32_t reserved[6]; }; // ANativeWindow_Buffer

static jlong openWindow(JNIEnv *env, jclass c, jobject surface) {
    static struct window *(*from)(JNIEnv *, jobject);
    if (!from) from = dlsym(RTLD_DEFAULT, "ANativeWindow_fromSurface");
    return from && surface ? (jlong)from(env, surface) : 0;
}
static void closeWindow(JNIEnv *env, jclass c, jlong window) {
    static void (*release)(struct window *);
    if (!release) release = dlsym(RTLD_DEFAULT, "ANativeWindow_release");
    if (release && window) release((struct window *)window);
}

static vImage_Error turn(const vImage_Buffer *from, const vImage_Buffer *to, int degrees) {
    static const uint8_t black[4];
    return vImageRotate90_ARGB8888(from, to, degrees == 90 ? kRotate90DegreesClockwise : degrees == 180 ? kRotate180DegreesClockwise : kRotate270DegreesClockwise, black, kvImageNoFlags);
}

/** Paints a picture in another size. It is scaled as YUV, which is less than half the work. */
static void scale(CVPixelBufferRef image, struct view v, int matrix, const vImage_Buffer *to, const uint8_t map[4]) {
    size_t w = (to->width + 1) & ~1ul, h = (to->height + 1) & ~1ul;
    CVPixelBufferRef small = NULL;
    if (CVPixelBufferCreate(NULL, w, h, CVPixelBufferGetPixelFormatType(image), NULL, &small)) return;
    CVPixelBufferLockBaseAddress(image, kCVPixelBufferLock_ReadOnly);
    CVPixelBufferLockBaseAddress(small, 0);
    size_t ys = CVPixelBufferGetBytesPerRowOfPlane(image, 0), uvs = CVPixelBufferGetBytesPerRowOfPlane(image, 1);
    vImage_Buffer y = {(uint8_t *)CVPixelBufferGetBaseAddressOfPlane(image, 0) + v.y * ys + v.x, v.h, v.w, ys};
    vImage_Buffer uv = {(uint8_t *)CVPixelBufferGetBaseAddressOfPlane(image, 1) + v.y / 2 * uvs + v.x, (v.h + 1) / 2, (v.w + 1) / 2, uvs};
    vImage_Buffer sy = {CVPixelBufferGetBaseAddressOfPlane(small, 0), h, w, CVPixelBufferGetBytesPerRowOfPlane(small, 0)};
    vImage_Buffer suv = {CVPixelBufferGetBaseAddressOfPlane(small, 1), h / 2, w / 2, CVPixelBufferGetBytesPerRowOfPlane(small, 1)};
    vImageScale_Planar8(&y, &sy, NULL, kvImageEdgeExtend);
    vImageScale_CbCr8(&uv, &suv, NULL, kvImageEdgeExtend);
    CVPixelBufferUnlockBaseAddress(small, 0);
    CVPixelBufferUnlockBaseAddress(image, kCVPixelBufferLock_ReadOnly);
    paint(small, (struct view){0, 0, (int)to->width, (int)to->height}, matrix, to, map);
    CVPixelBufferRelease(small);
}

/** Paints a picture, turned clockwise, so that it fills `to`. With `cut`, it keeps its shape, and what does not fit is left out. */
static void fill(CVPixelBufferRef image, int matrix, int degrees, int cut, const vImage_Buffer *to, const uint8_t map[4]) {
    struct view v = seen(image);
    int across = degrees % 180 != 0, w = (int)(across ? to->height : to->width), h = (int)(across ? to->width : to->height);
    if (cut && (int64_t)v.w * h != (int64_t)v.h * w) {
        int cw = (int)((int64_t)v.h * w / h) & ~1, ch = (int)((int64_t)v.w * h / w) & ~1;
        if (cw < v.w && cw > 0) { v.x += (v.w - cw) / 2 & ~1; v.w = cw; }
        else if (ch < v.h && ch > 0) { v.y += (v.h - ch) / 2 & ~1; v.h = ch; }
    }
    vImage_Buffer straight = *to;
    if (degrees) straight = (vImage_Buffer){malloc((size_t)w * h * 4), h, w, (size_t)w * 4};
    if (!straight.data) return;
    if (w == v.w && h == v.h) paint(image, v, matrix, &straight, map);
    else scale(image, v, matrix, &straight, map);
    if (degrees) {
        turn(&straight, to, degrees);
        free(straight.data);
    }
}
static const uint8_t RGBA_ORDER[4] = {1, 2, 3, 0};

/** Puts a picture on a surface, in this size or in its own if that is 0. Returns 0, or a negative number if the surface is gone or has no room. */
static jint show(JNIEnv *env, jclass c, jlong picture, jlong window, jint matrix, jint degrees, jint width, jint height, jboolean cut, jlong time) {
    struct window *w = (struct window *)window;
    struct view v = seen(imageOf(picture));
    int across = degrees % 180 != 0, e;
    if (width <= 0 || height <= 0) { width = across ? v.h : v.w; height = across ? v.w : v.h; }
    struct pixels to = {0};
    if ((e = w->perform(w, SET_DIMENSIONS, width, height)) || (e = w->perform(w, SET_FORMAT, RGBA))) return e;
    w->perform(w, SET_TIME, (int64_t)time);
    if ((e = w->perform(w, LOCK, &to, NULL))) return e;
    fill(imageOf(picture), matrix, degrees, cut, &(vImage_Buffer){to.bits, to.h, to.w, (size_t)to.stride * 4}, RGBA_ORDER);
    return w->perform(w, UNLOCK_AND_POST);
}

/** Paints a picture into a buffer with this many pixels. */
static void draw(JNIEnv *env, jclass c, jlong picture, jobject buffer, jint width, jint height, jint matrix, jint degrees, jboolean blueFirst) {
    static const uint8_t bgra[4] = {3, 2, 1, 0};
    fill(imageOf(picture), matrix, degrees, 0, &(vImage_Buffer){(*env)->GetDirectBufferAddress(env, buffer), height, width, (size_t)width * 4}, blueFirst ? bgra : RGBA_ORDER);
}

int registerVideo(JNIEnv *env, jclass frames) {
    static const JNINativeMethod natives[] = {
        {"openDecoder", "(Z)J", openDecoder}, {"closeDecoder", "(J)V", closeDecoder}, {"decode", "(JLjava/nio/ByteBuffer;II[J)I", decode},
        {"drop", "(J)V", drop}, {"describe", "(J[I)V", describe}, {"copy", "(JLjava/nio/ByteBuffer;IIZ)V", copy},
        {"openWindow", "(Landroid/view/Surface;)J", openWindow}, {"closeWindow", "(J)V", closeWindow}, {"show", "(JJIIIIZJ)I", show},
        {"draw", "(JLjava/nio/ByteBuffer;IIIIZ)V", draw},
    };
    return (*env)->RegisterNatives(env, frames, natives, sizeof natives / sizeof *natives);
}
