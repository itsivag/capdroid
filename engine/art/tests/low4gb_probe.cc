// Test a normal native executable's ability to obtain a low-address ART map.
// This is a runtime-prerequisite diagnostic, not a passing DEX-file test.
// No MAP_FIXED, linker layout changes, or system security changes.
#include "base/mem_map.h"
#include <sys/mman.h>
#include <unistd.h>
#include <cstdint>
#include <iostream>
#include <string>

int main() {
  art::MemMap::Init();
  int rc = 0;
  {
    const size_t page = art::MemMap::GetPageSize();
    if (page != static_cast<size_t>(sysconf(_SC_PAGESIZE))) {
      std::cerr << "ART and host page sizes differ\n";
      rc = 2;
    } else {
      std::string error;
      // A single explicit non-fixed hint avoids an unbounded scan of low memory.
      auto low = art::MemMap::MapAnonymous(
          "capdroid-low4gb-probe", reinterpret_cast<uint8_t*>(0x10000000),
          page, PROT_READ | PROT_WRITE, true, false, nullptr, &error);
      if (!low.IsValid()) {
        std::cerr << "BLOCKED: low-address ART map unavailable: " << error << '\n';
        rc = 3;
      } else {
        const auto address = reinterpret_cast<uintptr_t>(low.Begin());
        if (address + page >= 0x100000000ULL || address % page != 0) {
          std::cerr << "unexpected address outside the low 4 GiB range\n";
          rc = 2;
        } else {
          low.Begin()[0] = 17;
          if (!low.Protect(PROT_READ) || low.Begin()[0] != 17) {
            rc = 2;
          } else {
            std::cout << "low-address ART map: pass at 0x" << std::hex << address << '\n';
          }
        }
      }
    }
  }
  art::MemMap::Shutdown();
  return rc;
}
