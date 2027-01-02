// There is no HwBinder, and local Binder objects are called directly: a thread is never serving a call from the kernel.
#pragma once

namespace android {
enum class BinderCallType { NONE, BINDER, HWBINDER };
inline BinderCallType getCurrentServingCall() { return BinderCallType::NONE; }
}  // namespace android
