// PixelCopy and TextureView.getBitmap() without a GPU, in place of the stand-in of Android's host build, which never answers.
#include "Readback.h"

#include <capdroid_frames.h>

#include <SkCanvas.h>
#include <SkImage.h>
#include <SkPixmap.h>
#include <system/window.h>

#include "DeferredLayerUpdater.h"
#include "Layer.h"

using namespace android::uirenderer::renderthread;

namespace android {
namespace uirenderer {

/** Draws `from` of the picture over all of the bitmap. */
static void fill(const sk_sp<SkImage>& image, const SkRect& from, SkBitmap* bitmap) {
    SkCanvas canvas(*bitmap);
    SkPaint paint;
    paint.setBlendMode(SkBlendMode::kSrc);
    canvas.drawImageRect(image, from, SkRect::MakeIWH(bitmap->width(), bitmap->height()), SkSamplingOptions(SkFilterMode::kLinear), &paint,
                         SkCanvas::kStrict_SrcRectConstraint);
    bitmap->notifyPixelsChanged();
}

void Readback::copySurfaceInto(ANativeWindow* window, const std::shared_ptr<CopyRequest>& request) {
    struct Taken {
        sk_sp<SkImage> image;
    } taken;
    const CapdroidRead read = [](void* to, const void* rgba, int width, int height, int rowBytes) {
        const SkImageInfo info = SkImageInfo::Make(width, height, kRGBA_8888_SkColorType, kPremul_SkAlphaType, SkColorSpace::MakeSRGB());
        static_cast<Taken*>(to)->image = SkImages::RasterFromPixmapCopy(SkPixmap(info, rgba, rowBytes));
    };
    const int error = window->perform(window, CAPDROID_WINDOW_READ, read, static_cast<void*>(&taken));
    if (error != 0 || !taken.image) {
        return request->onCopyFinished(error == -ENODATA ? CopyResult::SourceEmpty : CopyResult::SourceInvalid);
    }
    SkRect from = SkRect::MakeIWH(taken.image->width(), taken.image->height());
    const SkRect wanted = SkRect::MakeLTRB(request->srcRect.left, request->srcRect.top, request->srcRect.right, request->srcRect.bottom);
    if (!wanted.isEmpty() && !from.intersect(wanted)) return request->onCopyFinished(CopyResult::UnknownError);
    SkBitmap bitmap = request->getDestinationBitmap(from.width(), from.height());
    if (bitmap.drawsNothing()) return request->onCopyFinished(CopyResult::DestinationInvalid);
    fill(taken.image, from, &bitmap);
    request->onCopyFinished(CopyResult::Success);
}

CopyResult Readback::copyHWBitmapInto(Bitmap*, SkBitmap*) {
    return CopyResult::UnknownError;
}

CopyResult Readback::copyLayerInto(DeferredLayerUpdater* deferredLayer, SkBitmap* bitmap) {
    deferredLayer->apply();
    Layer* layer = deferredLayer->backingLayer();
    if (layer == nullptr || !layer->getImage()) return CopyResult::SourceEmpty;
    fill(layer->getImage(), layer->getCurrentCropRect(), bitmap);
    return CopyResult::Success;
}

CopyResult Readback::copyImageInto(const sk_sp<SkImage>& image, SkBitmap* bitmap) {
    fill(image, SkRect::MakeIWH(image->width(), image->height()), bitmap);
    return CopyResult::Success;
}

CopyResult Readback::copyImageInto(const sk_sp<SkImage>& image, const Rect& srcRect, SkBitmap* bitmap) {
    fill(image, SkRect::MakeLTRB(srcRect.left, srcRect.top, srcRect.right, srcRect.bottom), bitmap);
    return CopyResult::Success;
}

bool Readback::copyLayerInto(Layer*, const SkRect*, const SkRect*, SkBitmap*) {
    return false;
}

}  // namespace uirenderer
}  // namespace android
