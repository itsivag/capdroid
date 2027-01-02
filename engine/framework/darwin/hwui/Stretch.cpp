#include "capdroid_stretch.h"

#include <SkBitmap.h>
#include <SkPixmap.h>

#include <algorithm>
#include <cmath>
#include <vector>

namespace android::uirenderer {
namespace {

/** Between two pixels of the source: `part` of 256 from the second one. */
struct Between {
    int first, second;
    uint32_t part;
};

/** computeOverscroll in StretchEffect.cpp's shader, where the affected distance is the whole length. */
float source(float at, float pulled, float length) {
    constexpr float kInterpolation = 0.7f;
    const float stretched = length / (1 + std::abs(pulled));
    if (pulled > 0) {
        if (at > length) return stretched - length + at;
        const float away = length - at;
        return stretched - away / (1 + pulled * (1 + (away / length - 1) * kInterpolation));
    }
    if (pulled < 0) {
        if (at < 0) return length - stretched + at;
        return length - (stretched - at / (1 - pulled * (1 + (at / length - 1) * kInterpolation)));
    }
    return at;
}

/** For each pixel from `begin` to `end`. `shift` is where the source begins, and `size` its length: beyond it, its last pixel goes on. */
std::vector<Between> places(int begin, int end, float pulled, float length, int shift, int size) {
    std::vector<Between> all;
    all.reserve(end - begin);
    for (int i = begin; i < end; i++) {
        const float at = source(i + 0.5f, pulled, length) - shift - 0.5f, low = std::floor(at);
        const int first = static_cast<int>(low);
        all.push_back({std::clamp(first, 0, size - 1), std::clamp(first + 1, 0, size - 1), static_cast<uint32_t>((at - low) * 256)});
    }
    return all;
}

/** Two of the four channels at once. */
inline uint32_t mix(uint32_t a, uint32_t b, uint32_t part) {
    constexpr uint32_t kTwo = 0x00ff00ff, kHalf = 0x00800080;
    const uint32_t even = ((a & kTwo) * (256 - part) + (b & kTwo) * part + kHalf) >> 8 & kTwo;
    const uint32_t odd = ((a >> 8 & kTwo) * (256 - part) + (b >> 8 & kTwo) * part + kHalf) & ~kTwo;
    return even | odd;
}

}  // namespace

sk_sp<SkImage> stretchOnCpu(const StretchEffect& stretch, float width, float height, const sk_sp<SkImage>& from, SkIPoint shift, const SkIRect& to) {
    SkPixmap pixels;
    SkBitmap made;
    if (!from || to.isEmpty() || !from->peekPixels(&pixels) || pixels.info().bytesPerPixel() != 4 || pixels.alphaType() == kUnpremul_SkAlphaType ||
        (pixels.colorType() != kRGBA_8888_SkColorType && pixels.colorType() != kBGRA_8888_SkColorType) ||
        !made.tryAllocPixels(pixels.info().makeWH(to.width(), to.height()))) {
        return nullptr;
    }
    const SkVector pulled = stretch.getStretchDirection();
    const auto rows = places(to.top(), to.bottom(), pulled.y(), height, shift.y(), pixels.height());
    const auto columns = places(to.left(), to.right(), pulled.x(), width, shift.x(), pixels.width());
    const int count = to.width();
    const int left = to.left() - shift.x();
    const bool straight = pulled.x() == 0 && left >= 0 && left + count <= pixels.width();
    for (int y = 0; y < to.height(); y++) {
        const uint32_t *first = pixels.addr32(0, rows[y].first), *second = pixels.addr32(0, rows[y].second);
        const uint32_t part = rows[y].part;
        uint32_t* out = made.getAddr32(0, y);
        if (straight) {
            for (int x = 0; x < count; x++) out[x] = mix(first[left + x], second[left + x], part);
        } else {
            for (int x = 0; x < count; x++) {
                const Between& c = columns[x];
                out[x] = mix(mix(first[c.first], first[c.second], c.part), mix(second[c.first], second[c.second], c.part), part);
            }
        }
    }
    made.setImmutable();
    return made.asImage();
}

}  // namespace android::uirenderer
