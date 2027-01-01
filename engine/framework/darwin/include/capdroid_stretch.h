#pragma once
#include <SkImage.h>
#include <SkRect.h>

#include "effects/StretchEffect.h"

namespace android::uirenderer {
/**
 * What StretchEffect::getShader paints into `to`, as a picture: a list that is pulled beyond its end. Skia runs the shader one step after
 * the other for every pixel if there is no graphics card, which takes longer than a frame. But each row comes from one place, and each
 * column too, so it is enough to ask once for each. Null if the pixels are not such that this can read them.
 */
sk_sp<SkImage> stretchOnCpu(const StretchEffect& stretch, float width, float height, const sk_sp<SkImage>& from, SkIPoint shift, const SkIRect& to);
}
