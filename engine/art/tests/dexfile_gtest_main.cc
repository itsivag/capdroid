// CapDroid-owned harness for the upstream, runtime-independent DEX file tests.
// The upstream ART gtest main initializes Runtime/Locks, which are not built
// at this stage. The file-loader tests require the genuine MemMap initialization.
#include "base/mem_map.h"
#include "gtest/gtest.h"

int main(int argc, char** argv) {
  art::MemMap::Init();
  ::testing::InitGoogleTest(&argc, argv);
  const int result = RUN_ALL_TESTS();
  art::MemMap::Shutdown();
  return result;
}
