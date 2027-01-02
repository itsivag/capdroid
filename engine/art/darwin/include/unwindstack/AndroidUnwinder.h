// Stands for Android's reader of native stacks, which needs Linux. ART hands it from function to function, and on a Mac leaves the
// native part of a stack out.
#pragma once
#include <string>
#include <vector>
namespace unwindstack {
class AndroidLocalUnwinder {
 public:
  AndroidLocalUnwinder() {}
  AndroidLocalUnwinder(const std::vector<std::string>&, const std::vector<std::string>&) {}
  void set_use_global_elf_cache(bool) {}
};
}
