// How hwui, which has no GPU here, gets at the pictures of surfaces: of a SurfaceTexture for a TextureView, and of any window
// for PixelCopy. The pictures are in libandroid_runtime.so and libcapdroid_app.so, which hwui does not link to.
#pragma once

#include <utils/RefBase.h>

#include <cstdint>
#include <vector>

/** What SurfaceTexture.mSurfaceTexture points to. */
class CapdroidTexture : public android::VirtualLightRefBase {
public:
    /** The picture that updateTexImage() took last, as RGBA. False if there is none. */
    virtual bool picture(std::vector<uint8_t>& to, int* width, int* height) = 0;
    virtual void updateTexImage() = 0;
};

// An operation of ANativeWindow::perform(), with a CapdroidRead and what it is given: calls it with the last picture that was
// queued. Fails with -ENODATA if there is none yet.
#define CAPDROID_WINDOW_READ 1000
typedef void (*CapdroidRead)(void* to, const void* rgba, int width, int height, int rowBytes);

// For who draws only a part of each frame, in place of dequeueBuffer(). BEGIN, with an ANativeWindowBuffer** and a bool*, gives the buffer,
// and whether there is a last frame to continue. KEEP, with the four borders as int, says what is drawn again, before it is drawn: the
// buffer then has the last frame everywhere else, and anything within. A window that does not know BEGIN leaves the buffer as it was.
#define CAPDROID_WINDOW_BEGIN 1002
#define CAPDROID_WINDOW_KEEP 1003
