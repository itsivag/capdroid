// Real upstream ART MemMap proof for the proposed high-address aperture.
// Only reservation/splitting/protection is exercised; no ART reference patch,
// class loading or managed heap/GC is involved.
#include "base/mem_map.h"

#include <sys/mman.h>
#include <unistd.h>

#include <cstdint>
#include <iostream>
#include <string>

namespace {
constexpr uint64_t kWindowSize = uint64_t{1} << 32;
constexpr uint64_t kFarOffset = uint64_t{1} << 31;

bool Run() {
  const auto page = art::MemMap::GetPageSize();
  if (page != static_cast<size_t>(sysconf(_SC_PAGESIZE)) ||
      kWindowSize % page != 0 || kFarOffset % page != 0) return false;
  std::string error;
  // Request normal high-address space with no low_4gb requirement and
  // no executable permissions. The large region is reserved, not committed.
  auto reservation = art::MemMap::MapAnonymous(
      "capdroid-heap-aperture", static_cast<size_t>(kWindowSize), PROT_NONE, false, &error);
  if (!reservation.IsValid() || reservation.Size() != kWindowSize) {
    std::cerr << "ART reservation failed: " << error << '\n';
    return false;
  }
  const uintptr_t base = reinterpret_cast<uintptr_t>(reservation.Begin());
  if (base < kWindowSize || base % page != 0) return false;

  auto first_guard = reservation.TakeReservedMemory(page);
  auto first_page = reservation.TakeReservedMemory(page);
  auto gap = reservation.TakeReservedMemory(kFarOffset - 2 * page);
  auto far_page = reservation.TakeReservedMemory(page);
  if (!first_guard.IsValid() || first_guard.GetProtect() != PROT_NONE ||
      !first_page.IsValid() || first_page.Size() != page ||
      !gap.IsValid() || gap.GetProtect() != PROT_NONE ||
      !far_page.IsValid() || far_page.Size() != page ||
      reservation.GetProtect() != PROT_NONE ||
      reinterpret_cast<uintptr_t>(first_page.Begin()) != base + page ||
      reinterpret_cast<uintptr_t>(far_page.Begin()) != base + kFarOffset ||
      reinterpret_cast<uintptr_t>(reservation.Begin()) != base + kFarOffset + page ||
      reservation.Size() != kWindowSize - kFarOffset - page) {
    return false;
  }
  // The genuine upstream map bookkeeping owns each non-overlapping split.
  // No MAP_FIXED is needed: TakeReservedMemory splits within the existing
  // reservation; Protect changes just those complete pages.
  if (!first_page.Protect(PROT_READ | PROT_WRITE) ||
      !far_page.Protect(PROT_READ | PROT_WRITE)) return false;
  first_page.Begin()[0] = 42;
  far_page.Begin()[0] = 17;
  if (!first_page.Protect(PROT_READ) || first_page.Begin()[0] != 42 ||
      far_page.Begin()[0] != 17) return false;

  const auto offset = static_cast<uint32_t>(reinterpret_cast<uintptr_t>(far_page.Begin()) - base);
  if (offset != kFarOffset || reinterpret_cast<uint8_t*>(base + offset) != far_page.Begin()) {
    return false;
  }
  std::cout << "PASS: real ART MemMap reserved a 4 GiB high window, split guard/gap and two pages, "
               "protected and accessed sparse pages across the 2 GiB offset\n";
  return true;
}
}  // namespace

int main() {
  art::MemMap::Init();
  const bool ok = Run();
  art::MemMap::Shutdown();
  return ok ? 0 : 1;
}
