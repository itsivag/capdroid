// What Android's build makes of libs/hwui/HWUIProperties.sysprop. Neither property is ever set here.
#pragma once
#include <cstdint>
#include <optional>
namespace android::uirenderer {  // the module's name is the namespace
inline std::optional<bool> use_vulkan() { return std::nullopt; }
inline std::optional<std::int32_t> render_ahead() { return std::nullopt; }
}  // namespace android::uirenderer
