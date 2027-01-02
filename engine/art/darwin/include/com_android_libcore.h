// A flag of the core library's: threads get their niceness from Android's own calls, which a Mac does not have.
#pragma once
namespace com::android::libcore {
inline constexpr bool niceness_apis() { return false; }
inline constexpr bool v_apis() { return true; }
}
