//! Files: copying between two, room set aside in advance, files in memory, and the list of mounted disks.
use crate::sys::*;
use std::sync::atomic::{AtomicU32, Ordering};

/// `sendfile` of Linux: to any descriptor, and with its own position or with the file's.
#[no_mangle]
pub unsafe extern "C" fn capdroid_sendfile(to: c_int, from: c_int, offset: *mut i64, count: usize) -> isize {
    let mut buffer = [0u8; 64 * 1024];
    let mut done = 0;
    while done < count {
        let want = buffer.len().min(count - done);
        let got = if offset.is_null() { read(from, buffer.as_mut_ptr().cast(), want) } else { pread(from, buffer.as_mut_ptr().cast(), want, *offset) };
        if got <= 0 {
            return if got < 0 && done == 0 { -1 } else { done as isize };
        }
        let mut sent = 0;
        while sent < got {
            let n = write(to, buffer.as_ptr().add(sent as usize).cast(), (got - sent) as usize);
            if n < 0 {
                break;
            }
            sent += n;
        }
        if offset.is_null() {
            if sent < got {
                lseek(from, (sent - got) as i64, 1); // what was read and not sent stays to be read
            }
        } else {
            *offset += sent as i64;
        }
        done += sent as usize;
        if sent < got {
            return if done == 0 { -1 } else { done as isize };
        }
    }
    done as isize
}

/// Gives the error itself back, as this one call does.
#[no_mangle]
pub unsafe extern "C" fn posix_fallocate64(fd: c_int, offset: i64, length: i64) -> c_int {
    if offset < 0 || length <= 0 {
        return EINVAL;
    }
    let Some(end) = offset.checked_add(length) else { return EOVERFLOW };
    let size = lseek_end(fd);
    if size < 0 {
        return *__error();
    }
    if end > size {
        let mut store = fstore { flags: F_ALLOCATEALL, posmode: F_PEOFPOSMODE, offset: 0, length: end - size, bytesalloc: 0 };
        if fcntl(fd, F_PREALLOCATE, &mut store as *mut fstore) == -1 || ftruncate(fd, end) == -1 {
            return *__error();
        }
    }
    0
}

/// The size, without moving the position that others may be reading at.
unsafe fn lseek_end(fd: c_int) -> i64 {
    let at = lseek(fd, 0, 1);
    if at < 0 {
        return at;
    }
    let end = lseek(fd, 0, SEEK_END);
    lseek(fd, at, 0);
    end
}

/// A file in memory. macOS has them only with a name, which goes at once, and lets their size be set only once.
#[no_mangle]
pub unsafe extern "C" fn memfd_create(_name: *const c_char, _flags: c_uint) -> c_int {
    static NEXT: AtomicU32 = AtomicU32::new(0);
    let name = format!("/capdroid.{}.{}\0", getpid(), NEXT.fetch_add(1, Ordering::Relaxed));
    let fd = shm_open(name.as_ptr().cast(), O_RDWR | O_CREAT | O_EXCL, 0o600 as c_uint);
    if fd >= 0 {
        shm_unlink(name.as_ptr().cast());
        fcntl(fd, F_SETFD, FD_CLOEXEC);
    }
    fd
}

#[no_mangle]
pub extern "C" fn splice(_from: c_int, _at: *mut i64, _to: c_int, _to_at: *mut i64, _count: usize, _flags: c_uint) -> isize {
    fail(ENOSYS) as isize
}

// Java asks for these only to name the disk that a file is on, and to be told about changes in a folder.
#[no_mangle]
pub extern "C" fn setmntent(_path: *const c_char, _mode: *const c_char) -> *mut c_void {
    fail(ENOSYS);
    std::ptr::null_mut()
}
#[no_mangle]
pub extern "C" fn getmntent_r(_file: *mut c_void, _entry: *mut c_void, _buffer: *mut c_char, _length: c_int) -> *mut c_void {
    std::ptr::null_mut()
}
#[no_mangle]
pub extern "C" fn endmntent(_file: *mut c_void) -> c_int {
    1
}
#[no_mangle]
pub extern "C" fn inotify_init() -> c_int {
    fail(ENOSYS)
}
#[no_mangle]
pub extern "C" fn inotify_add_watch(_fd: c_int, _path: *const c_char, _mask: c_uint) -> c_int {
    fail(EBADF)
}
#[no_mangle]
pub extern "C" fn inotify_rm_watch(_fd: c_int, _watch: c_int) -> c_int {
    fail(EBADF)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn memory_file_and_copy() {
        unsafe {
            let (a, mut fds) = (memfd_create(c"x".as_ptr(), 0), [0; 2]);
            assert!(a >= 0);
            assert_eq!(ftruncate(a, 16384), 0);
            close(a);
            let path = std::env::temp_dir().join(format!("capdroid-linux-{}", std::process::id()));
            std::fs::write(&path, b"hello world").unwrap();
            let file = std::fs::OpenOptions::new().read(true).write(true).open(&path).unwrap();
            std::fs::remove_file(&path).unwrap();
            let fd = std::os::fd::AsRawFd::as_raw_fd(&file);
            pipe(fds.as_mut_ptr());
            let (mut at, mut text) = (6i64, [0u8; 32]);
            assert_eq!(capdroid_sendfile(fds[1], fd, &mut at, 100), 5);
            assert_eq!(at, 11);
            assert_eq!(read(fds[0], text.as_mut_ptr().cast(), 32), 5);
            assert_eq!(&text[..5], b"world");
            assert_eq!(posix_fallocate64(fd, 0, 100_000), 0);
            assert_eq!(file.metadata().unwrap().len(), 100_000);
            assert_eq!(posix_fallocate64(fd, 0, 10), 0);
            assert_eq!(file.metadata().unwrap().len(), 100_000);
            assert_eq!(posix_fallocate64(fd, 0, 0), EINVAL);
            let _ = fds.map(|f| close(f));
        }
    }
}
