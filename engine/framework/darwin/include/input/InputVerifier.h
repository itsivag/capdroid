// Android's InputVerifier is written in Rust. InputPublisher makes one, but asks it only with a debug flag that is off here.
#pragma once
#include <android-base/result.h>
#include <input/Input.h>
#include <string>

namespace android {
class InputVerifier {
public:
    explicit InputVerifier(const std::string&) {}
    android::base::Result<bool> processMovement(DeviceId, nsecs_t, int32_t, int32_t, int32_t, uint32_t, const PointerProperties*,
                                                const PointerCoords*, int32_t, int32_t = 0, nsecs_t = 0) {
        return android::base::Error() << "InputVerifier is not built";
    }
    void resetDevice(DeviceId) {}
};
}  // namespace android
