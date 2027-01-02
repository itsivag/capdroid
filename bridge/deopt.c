// A fault in apksim's build of Android's runtime (libart.dylib): where a compiled method has to go on in the interpreter, it marks
// the pending exception with 0x100 and looks for that mark in four places. In this build the five places that set it add the start of
// apksim's heap, and one of those that look for it adds it too. So the mark is read as an exception, and the app ends with SIGBUS at
// 0x7000000104. This happens on each "step out" of a debugger, and now and then without one. Both are put right here, before libart
// runs: one instruction each. A build without the fault has no such instructions, and is left as it is.
#include <dlfcn.h>
#include <libkern/OSCacheControl.h>
#include <mach-o/dyld.h>
#include <mach-o/getsect.h>
#include <mach/mach.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

enum { MARK = 0xD2802001,       // mov x1, #0x100       the mark, then
       HEAP = 0xF2C00E01,       // movk x1, #0x70, lsl #32      the heap's start: taken out
       NOTHING = 0xD503201F,    // nop
       DECODED = 0x9A8903F6,    // csel x22, xzr, x9, eq        the address that the pending exception stands for, then
       ITS_MARK = 0xF10402DF,   // cmp x22, #0x100              is that the mark? Instead: is the value itself?
       RAW_MARK = 0xF104011F }; // cmp x8, #0x100

static int writable(uint32_t *at, vm_prot_t how) {
    vm_address_t page = (vm_address_t)at & ~(vm_address_t)(vm_page_size - 1);
    return vm_protect(mach_task_self(), page, vm_page_size, FALSE, how) == KERN_SUCCESS;
}

static void added(const struct mach_header *header, intptr_t slide) {
    Dl_info info;
    if (!dladdr(header, &info) || !info.dli_fname) return;
    const char *name = strrchr(info.dli_fname, '/');
    if (!name || strcmp(name, "/libart.dylib")) return;
    unsigned long size = 0;
    uint32_t *text = (uint32_t *)getsectiondata((const struct mach_header_64 *)header, "__TEXT", "__text", &size);
    for (unsigned long i = 0; text && i + 1 < size / 4; i++) {
        uint32_t *at = text + i + 1, instead;
        if (text[i] == MARK && *at == HEAP) instead = NOTHING;
        else if (text[i] == DECODED && *at == ITS_MARK) instead = RAW_MARK;
        else continue;
        if (!writable(at, VM_PROT_READ | VM_PROT_WRITE | VM_PROT_COPY)) {
            fprintf(stderr, "apkbox bridge: the runtime's fault could not be put right\n");
            return;
        }
        *at = instead;
        writable(at, VM_PROT_READ | VM_PROT_EXECUTE);
        sys_icache_invalidate(at, 4);
    }
}

__attribute__((constructor)) static void loaded(void) {
    if (getenv("APKBOX_BUS") && (!strcmp(getprogname(), "apksim_engine") || !strcmp(getprogname(), "dalvikvm"))) _dyld_register_func_for_add_image(added);
}
