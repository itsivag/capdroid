//! The system calls that Android's own native code expects of Linux and that macOS does not have, with what macOS does have.
//!
//! Each function has the C signature and the behaviour of its manual page in section 2 of Linux's, as far as Android uses it. What macOS
//! cannot do at all fails with `ENOSYS`, as on a Linux without that call.
#![allow(non_camel_case_types)]
// They are C functions: what they get is the caller's word, as with the originals.
#![allow(clippy::missing_safety_doc)]

pub mod epoll;
pub mod files;
pub mod memory;
pub mod numbers;
pub mod proc;
pub mod process;
pub mod sockets;
mod sys;
