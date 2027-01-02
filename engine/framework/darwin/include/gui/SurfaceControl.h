// The host hwui build has no libgui. WebView's functor only holds a SurfaceControl; overlays are not created here.
#pragma once

#include <utils/RefBase.h>

namespace android {

class SurfaceControl : public RefBase {};

}
