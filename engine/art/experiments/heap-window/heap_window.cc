#include "heap_window.h"

#include <sys/mman.h>
#include <unistd.h>

#include <cerrno>
#include <cstring>
#include <limits>
#include <new>
#include <utility>

namespace capdroid::heap_lab {

// A native Darwin arm64 ABI leaf for validated references only. It preserves
// the zero/null sentinel and zero-extends uint32_t rather than sign-extending.
extern "C" uintptr_t capdroid_lab_decode_offset(uintptr_t base, uint32_t offset);

std::unique_ptr<HeapWindow> HeapWindow::Reserve(std::string& error) {
  static_assert(sizeof(uintptr_t) == 8 && sizeof(size_t) == 8);
  const long host_page = sysconf(_SC_PAGESIZE);
  if (host_page <= 0 || kWindowSize % static_cast<uint64_t>(host_page) != 0 ||
      static_cast<uint64_t>(host_page) > kWindowSize / 4 ||
      static_cast<uint64_t>(host_page) % kObjectAlignment != 0) {
    error = "unsupported host page size";
    return nullptr;
  }
  const auto page = static_cast<size_t>(host_page);
  // Only virtual address space is reserved; no executable permission and no
  // fixed mapping. Allocate metadata before mmap so allocation failure cannot
  // leak a window.
  std::vector<uint8_t> state;
  try {
    state.resize(static_cast<size_t>(kWindowSize) / page, 0);
  } catch (const std::bad_alloc&) {
    error = "could not allocate aperture page-state metadata";
    return nullptr;
  }
  void* area = mmap(nullptr, static_cast<size_t>(kWindowSize), PROT_NONE,
                    MAP_PRIVATE | MAP_ANON, -1, 0);
  if (area == MAP_FAILED) {
    error = std::string("mmap: ") + std::strerror(errno);
    return nullptr;
  }
  const auto address = reinterpret_cast<uintptr_t>(area);
  if (address == 0 || address % page != 0 ||
      address > std::numeric_limits<uintptr_t>::max() - kWindowSize) {
    munmap(area, static_cast<size_t>(kWindowSize));
    error = "invalid address window";
    return nullptr;
  }
  auto result = std::unique_ptr<HeapWindow>(
      new (std::nothrow) HeapWindow(area, page, std::move(state)));
  if (!result) {
    munmap(area, static_cast<size_t>(kWindowSize));
    error = "could not allocate aperture owner";
  }
  return result;
}

HeapWindow::~HeapWindow() {
  munmap(base_, static_cast<size_t>(kWindowSize));
}

bool HeapWindow::PageRange(uint64_t offset, uint64_t size, std::string& error) const {
  if (offset < first_offset() || offset >= end_offset() || size == 0 ||
      size > end_offset() - offset || offset % page_ != 0 || size % page_ != 0) {
    error = "unaligned, empty, overflowing, or guarded page range";
    return false;
  }
  return true;
}

bool HeapWindow::Commit(uint64_t offset, uint64_t size, std::string& error) {
  if (!PageRange(offset, size, error)) return false;
  const uint64_t first = offset / page_, last = (offset + size) / page_;
  for (uint64_t i = first; i < last; ++i) {
    if (state_[i] != 0) {
      error = "page already accessible";
      return false;
    }
  }
  if (mprotect(reinterpret_cast<void*>(base() + offset), static_cast<size_t>(size),
               PROT_READ | PROT_WRITE) != 0) {
    error = std::string("mprotect RW: ") + std::strerror(errno);
    return false;
  }
  for (uint64_t i = first; i < last; ++i) state_[i] = 1;
  return true;
}

bool HeapWindow::MakeReadOnly(uint64_t offset, uint64_t size, std::string& error) {
  if (!PageRange(offset, size, error)) return false;
  const uint64_t first = offset / page_, last = (offset + size) / page_;
  for (uint64_t i = first; i < last; ++i) {
    if (state_[i] != 1) {
      error = "only writable pages may transition to read-only";
      return false;
    }
  }
  if (mprotect(reinterpret_cast<void*>(base() + offset), static_cast<size_t>(size),
               PROT_READ) != 0) {
    error = std::string("mprotect R: ") + std::strerror(errno);
    return false;
  }
  for (uint64_t i = first; i < last; ++i) state_[i] = 2;
  return true;
}

bool HeapWindow::Accessible(uint64_t offset) const {
  return offset >= first_offset() && offset < end_offset() &&
         offset % kObjectAlignment == 0 && state_[offset / page_] != 0;
}

std::optional<Ref32> HeapWindow::Encode(const void* pointer, bool poison) const {
  if (!pointer) return Ref32{0};
  const auto address = reinterpret_cast<uintptr_t>(pointer);
  // Avoid subtraction wraparound and never truncate a host pointer to 32 bits.
  if (address < base()) return std::nullopt;
  const uint64_t offset = address - base();
  if (!Accessible(offset)) return std::nullopt;
  const auto raw = static_cast<uint32_t>(offset);
  return Ref32{poison ? uint32_t{0} - raw : raw};
}

std::optional<void*> HeapWindow::Decode(Ref32 reference, bool poison) const {
  const uint32_t raw = poison ? uint32_t{0} - reference.bits : reference.bits;
  if (!raw) return static_cast<void*>(nullptr);
  if (!Accessible(raw)) return std::nullopt;
  return reinterpret_cast<void*>(capdroid_lab_decode_offset(base(), raw));
}

std::optional<CookieRef64> HeapWindow::EncodeHandle(const void* pointer,
                                                   uint64_t cookie) const {
  if (!pointer) return CookieRef64{0};
  if (cookie > kCookieMask) return std::nullopt;
  const auto raw = Encode(pointer);
  if (!raw) return std::nullopt;
  return CookieRef64{(cookie << kCookieShift) | (raw->bits >> kObjectAlignmentShift)};
}

std::optional<void*> HeapWindow::DecodeHandle(CookieRef64 handle,
                                              uint64_t current_cookie) const {
  if (!handle.bits) return static_cast<void*>(nullptr);
  // Reject stale or oversized cookies. A forged non-null handle with zero
  // offset must never be silently treated as a valid null.
  constexpr uint64_t offset_mask = (uint64_t{1} << kCookieShift) - 1;
  if (current_cookie > kCookieMask ||
      (handle.bits >> kCookieShift) != current_cookie) return std::nullopt;
  const uint64_t offset = (handle.bits & offset_mask) << kObjectAlignmentShift;
  if (!offset) return std::nullopt;
  return Decode(Ref32{static_cast<uint32_t>(offset)});
}

}  // namespace capdroid::heap_lab
