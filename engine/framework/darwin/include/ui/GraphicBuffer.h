/*
 * The host graphics stub of GraphicBuffer, with the calls WebView's platform support makes.
 * There is no gralloc here: the buffer is memory of this process, RGBA, stride equal to the width.
 */
#pragma once

#include <stdint.h>
#include <sys/types.h>
#include <ui/ANativeObjectBase.h>
#include <ui/PixelFormat.h>
#include <ui/Rect.h>
#include <utils/Errors.h>
#include <utils/RefBase.h>

#include <vector>

namespace android {

class GraphicBuffer : public ANativeObjectBase<ANativeWindowBuffer, GraphicBuffer, RefBase> {
public:
    enum {
        USAGE_SW_READ_OFTEN = 0x00000003U,
        USAGE_SW_WRITE_OFTEN = 0x00000030U,
        USAGE_HW_TEXTURE = 0x00000100U,
    };

    GraphicBuffer(uint32_t w, uint32_t h) { allocate(w, h); }
    GraphicBuffer(uint32_t w, uint32_t h, PixelFormat, uint32_t) { allocate(w, h); }

    uint32_t getWidth() const { return static_cast<uint32_t>(width); }
    uint32_t getHeight() const { return static_cast<uint32_t>(height); }
    uint32_t getStride() const { return static_cast<uint32_t>(stride); }
    uint64_t getUsage() const { return 0; }
    PixelFormat getPixelFormat() const { return PIXEL_FORMAT_RGBA_8888; }
    Rect getBounds() const { return Rect(width, height); }
    status_t initCheck() const { return data.empty() && width != 0 ? NO_MEMORY : OK; }

    ANativeWindowBuffer* getNativeBuffer() const { return const_cast<GraphicBuffer*>(this); }

    status_t lock(uint32_t, void** vaddr) {
        *vaddr = data.data();
        return OK;
    }
    status_t unlock() { return OK; }

    status_t lockAsyncYCbCr(uint32_t, const Rect&, android_ycbcr*, int) { return OK; }
    status_t lockAsync(uint32_t, const Rect&, void** vaddr, int, int32_t* = nullptr, int32_t* = nullptr) {
        *vaddr = data.data();
        return OK;
    }
    status_t unlockAsync(int*) { return OK; }

private:
    void allocate(uint32_t w, uint32_t h) {
        data.resize(static_cast<size_t>(w) * h);
        reserved[0] = data.data();
        width = static_cast<int>(w);
        height = static_cast<int>(h);
        stride = static_cast<int>(w);
    }

    std::vector<uint32_t> data;
};

}  // namespace android
