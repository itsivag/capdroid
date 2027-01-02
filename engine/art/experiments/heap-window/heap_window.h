// CapDroid-owned reference-layout experiment. Not integrated into ART.
#pragma once

#include <cstddef>
#include <cstdint>
#include <memory>
#include <optional>
#include <string>
#include <utility>
#include <vector>

namespace capdroid::heap_lab {

constexpr uint64_t kWindowSize = uint64_t{1} << 32;
constexpr size_t kObjectAlignment = 8;

// Offsets are private to a window. Zero encodes a null reference; nonzero
// offsets must be aligned and within the accessible portion of that window.
// This does not prove the referenced object is live: a runtime/GC must do that.
struct Ref32 {
  uint32_t bits;
};
static_assert(sizeof(Ref32) == 4);

// Mirrors the bit budget of pinned ART's debug ObjPtr layout, but packs an
// aperture-relative aligned offset instead of an absolute low-4GB address.
constexpr unsigned kObjectAlignmentShift = 3;
constexpr unsigned kCookieShift = 32 - kObjectAlignmentShift;
constexpr uint64_t kCookieMask = (uint64_t{1} << (64 - kCookieShift)) - 1;
struct CookieRef64 {
  uint64_t bits;
};
static_assert(sizeof(CookieRef64) == 8);

class HeapWindow final {
 public:
  static std::unique_ptr<HeapWindow> Reserve(std::string& error);
  ~HeapWindow();
  HeapWindow(const HeapWindow&) = delete;
  HeapWindow& operator=(const HeapWindow&) = delete;

  uintptr_t base() const { return reinterpret_cast<uintptr_t>(base_); }
  size_t page_size() const { return page_; }
  uint64_t first_offset() const { return page_; }
  uint64_t end_offset() const { return kWindowSize - page_; }

  // Initial reservation is PROT_NONE. Only explicitly requested whole
  // pages can become writable. First and last page always remain guards.
  bool Commit(uint64_t offset, uint64_t size, std::string& error);
  bool MakeReadOnly(uint64_t offset, uint64_t size, std::string& error);

  // optional empty means invalid; a present zero or nullptr is valid null.
  std::optional<Ref32> Encode(const void* pointer, bool poison = false) const;
  std::optional<void*> Decode(Ref32 reference, bool poison = false) const;
  std::optional<CookieRef64> EncodeHandle(const void* pointer, uint64_t cookie) const;
  std::optional<void*> DecodeHandle(CookieRef64 handle, uint64_t current_cookie) const;

 private:
  HeapWindow(void* base, size_t page, std::vector<uint8_t> state)
      : base_(base), page_(page), state_(std::move(state)) {}
  bool PageRange(uint64_t offset, uint64_t size, std::string& error) const;
  bool Accessible(uint64_t offset) const;

  void* base_;
  size_t page_;
  // 0 = reserved/no access, 1 = RW, 2 = read-only.
  // Single-threaded experiment; real runtime needs synchronization and
  // allocation/liveness validation in addition to the bitmap.
  std::vector<uint8_t> state_;
};

}  // namespace capdroid::heap_lab
