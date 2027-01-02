// CapDroid-owned smoke test for the public libziparchive API, not a VM.
#include <ziparchive/zip_archive.h>

#include <cstdint>
#include <fstream>
#include <iostream>
#include <iterator>
#include <vector>

int main(int argc, char** argv) {
  if (argc != 4) {
    std::cerr << "usage: ziparchive-dex-test EXPECTED_DEX ARCHIVE TRUNCATED_ARCHIVE\n";
    return 2;
  }
  std::ifstream dex(argv[1], std::ios::binary);
  const std::vector<uint8_t> expected((std::istreambuf_iterator<char>(dex)), {});
  if (!dex.is_open() || expected.size() < 8 || expected[0] != 'd' ||
      expected[1] != 'e' || expected[2] != 'x' || expected[3] != '\n') {
    std::cerr << "expected a real DEX fixture\n";
    return 1;
  }
  ZipArchiveHandle zip = nullptr;
  if (OpenArchive(argv[2], &zip) != 0) {
    std::cerr << "could not open archive\n";
    return 1;
  }
  bool ok = true;
  for (const char* name : {"classes.dex", "classes2.dex"}) {
    ZipEntry64 entry;
    if (FindEntry(zip, name, &entry) != 0 || entry.uncompressed_length != expected.size()) {
      std::cerr << "entry absent or wrong size: " << name << '\n';
      ok = false;
      continue;
    }
    std::vector<uint8_t> output(expected.size());
    if (ExtractToMemory(zip, &entry, output.data(), output.size()) != 0 || output != expected) {
      std::cerr << "DEX extraction mismatch: " << name << '\n';
      ok = false;
    }
  }
  ZipEntry64 absent;
  if (FindEntry(zip, "missing.dex", &absent) == 0) ok = false;
  CloseArchive(zip);
  ZipArchiveHandle invalid = nullptr;
  if (OpenArchive(argv[3], &invalid) == 0) {
    CloseArchive(invalid);
    std::cerr << "truncated archive unexpectedly accepted\n";
    ok = false;
  }
  if (!ok) return 1;
  std::cout << "Verified stored and deflated DEX extraction; missing entry and truncated ZIP rejected.\n";
}
