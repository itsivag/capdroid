#include "heap_window.h"

#include <mach/mach.h>
#include <mach/mach_vm.h>
#include <atomic>
#include <cstdlib>
#include <iostream>
#include <limits>
#include <new>

using namespace capdroid::heap_lab;

#define REQUIRE(check) do { \
  if (!(check)) { std::cerr << "FAIL line " << __LINE__ << ": " #check << '\n'; std::exit(1); } \
} while (false)

struct alignas(kObjectAlignment) Node {
  Ref32 next;
  uint32_t value;
};
static_assert(sizeof(Node) == 8);

static Ref32 Encode(const HeapWindow& window, const void* ptr, bool poison = false) {
  auto result = window.Encode(ptr, poison);
  REQUIRE(result.has_value());
  return *result;
}

static void* Decode(const HeapWindow& window, Ref32 reference, bool poison = false) {
  auto result = window.Decode(reference, poison);
  REQUIRE(result.has_value());
  return *result;
}

// Inspect the actual Mach VM region protections, rather than trusting our
// page-state metadata or mprotect return codes alone.
static vm_prot_t ProtectionAt(uintptr_t address) {
  mach_vm_address_t start = address;
  mach_vm_size_t size = 0;
  vm_region_basic_info_data_64_t info{};
  mach_msg_type_number_t count = VM_REGION_BASIC_INFO_COUNT_64;
  mach_port_t object = MACH_PORT_NULL;
  kern_return_t status = mach_vm_region(
      mach_task_self(), &start, &size, VM_REGION_BASIC_INFO_64,
      reinterpret_cast<vm_region_info_t>(&info), &count, &object);
  if (object != MACH_PORT_NULL) mach_port_deallocate(mach_task_self(), object);
  REQUIRE(status == KERN_SUCCESS);
  REQUIRE(start <= address && address - start < size);
  return info.protection;
}

extern "C" uintptr_t capdroid_lab_decode_offset(uintptr_t base, uint32_t offset);

int main() {
  std::string error;
  auto a = HeapWindow::Reserve(error);
  if (!a) { std::cerr << error << '\n'; return 1; }
  auto b = HeapWindow::Reserve(error);
  if (!b) { std::cerr << error << '\n'; return 1; }
  const uint64_t page = a->page_size();
  REQUIRE(page == b->page_size());
  REQUIRE(a->base() != b->base());
  REQUIRE(a->base() >= kWindowSize && b->base() >= kWindowSize);
  REQUIRE(a->base() % page == 0 && b->base() % page == 0);
  REQUIRE(ProtectionAt(a->base()) == VM_PROT_NONE);
  REQUIRE(ProtectionAt(b->base()) == VM_PROT_NONE);
  REQUIRE(ProtectionAt(a->base() + a->end_offset()) == VM_PROT_NONE);
  std::cout << "PASS: two 4 GiB virtual windows above low 4 GiB; host page " << page << " bytes\n";

  REQUIRE(!a->Commit(0, page, error));
  REQUIRE(!a->Commit(a->end_offset(), page, error));
  REQUIRE(!a->Commit(a->first_offset() + 1, page, error));
  REQUIRE(!a->Commit(a->first_offset(), 0, error));
  REQUIRE(!a->Commit(a->first_offset(), std::numeric_limits<uint64_t>::max(), error));
  REQUIRE(!a->MakeReadOnly(page, page, error));
  const uint64_t first = a->first_offset();
  const uint64_t far = uint64_t{1} << 31;
  const uint64_t last = a->end_offset() - page;
  for (auto* window : {a.get(), b.get()}) {
    for (uint64_t offset : {first, far, last}) {
      REQUIRE(window->Commit(offset, page, error));
      REQUIRE(!window->Commit(offset, page, error));
      REQUIRE(ProtectionAt(window->base() + offset) == (VM_PROT_READ | VM_PROT_WRITE));
    }
  }
  REQUIRE(ProtectionAt(a->base()) == VM_PROT_NONE);
  REQUIRE(ProtectionAt(a->base() + 2 * page) == VM_PROT_NONE);
  REQUIRE(ProtectionAt(a->base() + a->end_offset()) == VM_PROT_NONE);
  std::cout << "PASS: six sparse pages committed; guard/overflow/overlap requests rejected\n";

  REQUIRE(Encode(*a, nullptr).bits == 0);
  REQUIRE(Encode(*a, nullptr, true).bits == 0);
  REQUIRE(Decode(*a, Ref32{0}) == nullptr);
  REQUIRE(Decode(*a, Ref32{0}, true) == nullptr);
  REQUIRE(capdroid_lab_decode_offset(a->base(), 0) == 0);
  REQUIRE(!a->Encode(reinterpret_cast<void*>(a->base())));
  REQUIRE(!a->Encode(reinterpret_cast<void*>(a->base() + first + 1)));
  REQUIRE(!a->Encode(reinterpret_cast<void*>(a->base() + 2 * page)));
  REQUIRE(!a->Encode(reinterpret_cast<void*>(a->base() + a->end_offset())));
  REQUIRE(!a->Decode(Ref32{1}));
  REQUIRE(!a->Decode(Ref32{static_cast<uint32_t>(2 * page)}));
  REQUIRE(!a->Decode(Ref32{static_cast<uint32_t>(a->end_offset())}));
  REQUIRE(!a->Decode(Ref32{UINT32_MAX}));
  REQUIRE(!a->Encode(&error));
  REQUIRE(!a->Encode(reinterpret_cast<void*>(b->base() + first)));
  std::cout << "PASS: null, alignment, ownership, guard and uncommitted-reference checks\n";

  auto* a1 = new (reinterpret_cast<void*>(a->base() + first)) Node{{0}, 42};
  auto* a2 = new (reinterpret_cast<void*>(a->base() + far)) Node{{0}, 77};
  auto* a3 = new (reinterpret_cast<void*>(a->base() + a->end_offset() - sizeof(Node)))
      Node{{0}, 99};
  a1->next = Encode(*a, a2);
  a2->next = Encode(*a, a3);
  REQUIRE(a1->next.bits == 0x80000000u);
  REQUIRE(Decode(*a, a1->next) == a2);
  REQUIRE(Decode(*a, a2->next) == a3);
  for (const auto* n : {a1, a2, a3}) {
    const auto encoded = Encode(*a, n);
    REQUIRE(Decode(*a, encoded) == n);
    const auto poisoned = Encode(*a, n, true);
    REQUIRE(poisoned.bits == uint32_t{0} - encoded.bits);
    REQUIRE(Decode(*a, poisoned, true) == n);
  }
  std::cout << "PASS: 32-bit references, poisoning and unsigned ARM64 decode across high offsets\n";

  // The stored heap field remains one atomic uint32_t. Test real native CAS
  // on poisoned reference bits without pretending to implement ART's Java
  // volatile semantics, thread attachment or garbage-collector barriers.
  static_assert(sizeof(std::atomic<uint32_t>) == sizeof(Ref32));
  std::atomic<uint32_t> field{Encode(*a, a2, true).bits};
  REQUIRE(field.is_lock_free());
  uint32_t expected = Encode(*a, a2, true).bits;
  REQUIRE(field.compare_exchange_strong(expected, Encode(*a, a3, true).bits));
  REQUIRE(Decode(*a, Ref32{field.load()}, true) == a3);
  expected = Encode(*a, a2, true).bits;
  REQUIRE(!field.compare_exchange_strong(expected, 0));
  REQUIRE(expected == Encode(*a, a3, true).bits);
  REQUIRE(field.compare_exchange_strong(expected, 0));
  REQUIRE(Decode(*a, Ref32{field.load()}, true) == nullptr);
  std::cout << "PASS: four-byte lock-free encoded-reference CAS, mismatch and null transition\n";

  constexpr uint64_t cookie = kCookieMask - 1;
  const auto handle = a->EncodeHandle(a3, cookie);
  REQUIRE(handle.has_value());
  const auto decoded = a->DecodeHandle(*handle, cookie);
  REQUIRE(decoded.has_value() && *decoded == a3);
  REQUIRE(!a->DecodeHandle(*handle, cookie - 1));
  REQUIRE(!a->EncodeHandle(a3, kCookieMask + 1));
  REQUIRE(!a->DecodeHandle(CookieRef64{cookie << kCookieShift}, cookie));
  const auto null_handle = a->EncodeHandle(nullptr, cookie);
  REQUIRE(null_handle.has_value() && null_handle->bits == 0);
  const auto null_ptr = a->DecodeHandle(*null_handle, 0);
  REQUIRE(null_ptr.has_value() && *null_ptr == nullptr);
  std::cout << "PASS: aligned 29-bit offset plus 35-bit debug cookie; stale handles rejected\n";

  // Relocate only an owned, trivial three-node record fixture; this is not an
  // ART image relocation claim. Encoded fields remain unchanged at a new base.
  auto* b1 = new (reinterpret_cast<void*>(b->base() + first)) Node(*a1);
  auto* b2 = new (reinterpret_cast<void*>(b->base() + far)) Node(*a2);
  auto* b3 = new (reinterpret_cast<void*>(b->base() + b->end_offset() - sizeof(Node))) Node(*a3);
  REQUIRE(Decode(*b, b1->next) == b2);
  REQUIRE(Decode(*b, b2->next) == b3);
  REQUIRE(b1->value == 42 && b2->value == 77 && b3->value == 99);
  REQUIRE(a->MakeReadOnly(first, page, error));
  REQUIRE(!a->Commit(first, page, error));
  REQUIRE(ProtectionAt(a->base() + first) == VM_PROT_READ);
  REQUIRE(ProtectionAt(a->base() + far) == (VM_PROT_READ | VM_PROT_WRITE));
  REQUIRE(a1->value == 42 && Decode(*a, Encode(*a, a1)) == a1);
  std::cout << "PASS: relative fixture relocation and real read-only protection transition\n";
  std::cout << "All seven heap-window experiment groups passed. No ART VM/GC is involved.\n";
}
