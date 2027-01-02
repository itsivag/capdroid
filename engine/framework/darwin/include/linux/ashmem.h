// The constants of ashmem that core/jni names. libcutils' host ashmem (unlinked temporary files) does the work.
#pragma once
#define ASHMEM_NAME_LEN 256
#define ASHMEM_NOT_PURGED 0
#define ASHMEM_WAS_PURGED 1
#define ASHMEM_IS_UNPINNED 0
#define ASHMEM_IS_PINNED 1
