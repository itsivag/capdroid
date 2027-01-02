// CapDroid-owned experiment, normal Darwin arm64 C ABI.
// x0: validated aperture base; w1: validated unsigned byte offset or zero.
// Return full-width native pointer. No ART production ABI is implied.
.text
.p2align 2
.globl _capdroid_lab_decode_offset
_capdroid_lab_decode_offset:
    cbz     w1, Lnull
    add     x0, x0, w1, uxtw
    ret
Lnull:
    mov     x0, #0
    ret
