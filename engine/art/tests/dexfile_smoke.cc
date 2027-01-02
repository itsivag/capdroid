// CapDroid-owned native ART DEX container loader / structural verifier smoke test.
// No managed bytecode is executed.
#include "base/mem_map.h"
#include "dex/dex_file-inl.h"
#include "dex/dex_file_loader.h"
#include <iostream>
#include <string>
#include <vector>
static bool Check(const char* path, size_t count) {
  art::DexFileLoader loader{std::string(path)};
  std::string error;
  std::vector<std::unique_ptr<const art::DexFile>> files;
  if (!loader.Open(true, true, &error, &files) || files.size() != count) {
    std::cerr << "open/verify failed: " << path << ": " << error << '\n';
    return false;
  }
  for (const auto& f : files) {
    if (f->NumClassDefs()!=1 || std::string(f->GetClassDescriptor(f->GetClassDef(0))) != "LProbe;") return false;
    bool answer=false;
    for (uint32_t i=0;i<f->NumMethodIds();++i) if (f->GetMethodNameView(i)=="answer") answer=true;
    if (!answer) return false;
  }
  std::cout << "verified " << count << " DEX file(s): " << path << '\n';
  return true;
}
static bool Reject(const char* path) {
  art::DexFileLoader loader{std::string(path)};
  std::string error;
  std::vector<std::unique_ptr<const art::DexFile>> files;
  if (loader.Open(true, true, &error, &files)) { std::cerr << "unexpected acceptance: " << path << '\n'; return false; }
  std::cout << "rejected: " << error << '\n';
  return true;
}
int main(int argc,char** argv) {
  if (argc != 5) {
    std::cerr << "usage: dexfile-smoke DEX MULTIDEX_ZIP BAD_CHECKSUM BAD_STRUCTURE\n";
    return 2;
  }
  art::MemMap::Init();
  bool ok=Check(argv[1],1) && Check(argv[2],2) && Reject(argv[3]) && Reject(argv[4]);
  art::MemMap::Shutdown();
  return ok?0:1;
}
