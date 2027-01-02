// Functions that ART asks for and that a Mac has no use for.
extern "C" {
// of the memory checker HWASan, which is not in use
__attribute__((weak)) void* __hwasan_tag_pointer(const volatile void* p, unsigned char) { return const_cast<void*>(p); }
__attribute__((weak)) void __hwasan_handle_longjmp(const void*) {}
// Android's system trace, which is a part of its Linux
unsigned long long atrace_get_enabled_tags() { return 0; }
void atrace_begin_body(const char*) {}
void atrace_end_body() {}
// of Android's crash reports, a part of its Linux: "not handled here"
__attribute__((weak)) bool android_handle_signal(int, void*, void*) { return false; }
}
