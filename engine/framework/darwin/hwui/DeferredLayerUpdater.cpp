// The layer of a TextureView without a GPU: Android's DeferredLayerUpdater.cpp binds the SurfaceTexture's buffer as a texture,
// this one copies it into a bitmap, which LayerDrawable then draws with the layer's transform and paint.
#include "DeferredLayerUpdater.h"

#include <capdroid_frames.h>

#include <SkColorSpace.h>
#include <SkData.h>
#include <SkImageInfo.h>

#include "renderstate/RenderState.h"
#include "utils/PaintUtils.h"

namespace android {
namespace uirenderer {

DeferredLayerUpdater::DeferredLayerUpdater(RenderState& renderState)
        : mRenderState(renderState)
        , mBlend(false)
        , mSurfaceTexture(nullptr, [](ASurfaceTexture*) {})
        , mTransform(nullptr)
        , mGLContextAttached(false)
        , mUpdateTexImage(false)
        , mLayer(nullptr) {
    renderState.registerContextCallback(this);
}

DeferredLayerUpdater::~DeferredLayerUpdater() {
    setTransform(nullptr);
    mRenderState.removeContextCallback(this);
    destroyLayer();
}

void DeferredLayerUpdater::setSurfaceTexture(AutoTextureRelease&& consumer) {
    mSurfaceTexture = std::move(consumer);
    mUpdateTexImage = true;
}

void DeferredLayerUpdater::onContextDestroyed() {
    destroyLayer();
}

void DeferredLayerUpdater::destroyLayer() {
    if (!mLayer) return;
    mLayer->postDecStrong();
    mLayer = nullptr;
    mUpdateTexImage = true;
}

void DeferredLayerUpdater::setPaint(const SkPaint* paint) {
    mAlpha = PaintUtils::getAlphaDirect(paint);
    mMode = PaintUtils::getBlendModeDirect(paint);
    if (paint) {
        mColorFilter = paint->refColorFilter();
    } else {
        mColorFilter.reset();
    }
}

void DeferredLayerUpdater::apply() {
    if (!mLayer) {
        mLayer = new Layer(mRenderState, mColorFilter, mAlpha, mMode);
    }
    mLayer->setColorFilter(mColorFilter);
    mLayer->setAlpha(mAlpha, mMode);
    mLayer->setBlend(mBlend);
    mLayer->setSize(mWidth, mHeight);
    auto* texture = reinterpret_cast<CapdroidTexture*>(mSurfaceTexture.get());
    if (texture != nullptr && mUpdateTexImage) {
        mUpdateTexImage = false;
        texture->updateTexImage();
        std::vector<uint8_t> pixels;
        int width, height;
        if (texture->picture(pixels, &width, &height)) {
            const SkImageInfo info = SkImageInfo::Make(width, height, kRGBA_8888_SkColorType, kPremul_SkAlphaType, SkColorSpace::MakeSRGB());
            updateLayer(width != mWidth || height != mHeight, SkImages::RasterFromData(info, SkData::MakeWithCopy(pixels.data(), pixels.size()), width * 4),
                        0, SkRect::MakeIWH(width, height));
        }
    }
    if (mTransform) {
        mLayer->getTransform() = *mTransform;
        setTransform(nullptr);
    }
}

void DeferredLayerUpdater::updateLayer(bool forceFilter, const sk_sp<SkImage>& layerImage, const uint32_t transform, SkRect currentCrop, float) {
    mLayer->setForceFilter(forceFilter);
    mLayer->setCurrentCropRect(currentCrop);
    mLayer->setWindowTransform(transform);
    mLayer->setImage(layerImage);
}

void DeferredLayerUpdater::detachSurfaceTexture() {
    if (mSurfaceTexture.get()) {
        destroyLayer();
        mSurfaceTexture = nullptr;
    }
}

}  // namespace uirenderer
}  // namespace android
