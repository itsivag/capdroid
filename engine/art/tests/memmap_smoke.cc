// CapDroid-owned Darwin ART MemMap proof. No runtime or heap is started.
#include "base/mem_map.h"

#include <fcntl.h>
#include <sys/mman.h>
#include <unistd.h>

#include <cstdint>
#include <iostream>
#include <string>
#include <vector>

static bool CheckNativePageSize() {
  const size_t size = art::MemMap::GetPageSize();
  const long host = sysconf(_SC_PAGESIZE);
  std::cout << "ART page size=" << size << ", host page size=" << host << '\n';
  return host > 0 && size == static_cast<size_t>(host);
}

static bool CheckMappings(const char* file) {
  const size_t page = art::MemMap::GetPageSize();
  std::string error;
  auto mem = art::MemMap::MapAnonymous("capdroid-memmap-smoke", page + 1,
                                       PROT_READ | PROT_WRITE, false, &error);
  if (!mem.IsValid() || mem.BaseSize() != 2 * page ||
      reinterpret_cast<uintptr_t>(mem.BaseBegin()) % page != 0) {
    std::cerr << "anonymous map failed: " << error << '\n';
    return false;
  }
  mem.Begin()[0] = 42;
  mem.Begin()[page] = 17;
  if (!mem.Protect(PROT_READ) || mem.Begin()[0] != 42 || mem.Begin()[page] != 17) {
    std::cerr << "read-only protection transition failed\n";
    return false;
  }
  std::cout << "anonymous page rounding and read-only transition: pass\n";

  // Map a 4 KiB-aligned but 16 KiB-unaligned offset. ART must align the
  // underlying mmap to the host page size and expose the correct byte offset.
  int fd = open(file, O_RDONLY);
  if (fd < 0) return false;
  auto mapped = art::MemMap::MapFile(32, PROT_READ, MAP_PRIVATE, fd, 4096,
                                     false, file, &error);
  close(fd);
  if (!mapped.IsValid() || mapped.Size() != 32 ||
      mapped.Begin() - static_cast<uint8_t*>(mapped.BaseBegin()) != 4096 % page) {
    std::cerr << "file map failed: " << error << '\n';
    return false;
  }
  for (size_t i = 0; i < 32; ++i) {
    if (mapped.Begin()[i] != static_cast<uint8_t>(i ^ 0xa5)) return false;
  }
  std::cout << "file mapping with 4 KiB offset: pass\n";
  return true;
}

int main(int argc, char** argv) {
  if (argc != 2) return 2;
  art::MemMap::Init();
  const bool ok = CheckNativePageSize() && CheckMappings(argv[1]);
  art::MemMap::Shutdown();
  return ok ? 0 : 1;
}
