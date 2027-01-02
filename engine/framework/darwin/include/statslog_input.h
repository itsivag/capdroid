// In place of the header made from statsd's atoms: there is no statsd, so nothing is reported.
#pragma once
namespace android::input {
constexpr int INPUT_UNFINISHED_MOTION_EVENT_REPORTED = 0;
template <typename... T>
int stats_write(T...) {
    return 0;
}
}  // namespace android::input
