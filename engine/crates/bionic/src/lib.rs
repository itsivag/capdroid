//! Runs an app's own native libraries, which are made for Android on arm64, inside a macOS process.
//!
//! `loader` maps such a file and binds it; `libc` is Android's C library for it, on top of macOS's. Machine code runs as it is. Three things
//! are not the same on the two systems and are handled here: how functions with a variable number of arguments get them (`va`), where a
//! thread finds its own data (`tls`), and the numbers and structures that the C library shares with the kernel (`libc`).
#![allow(clippy::missing_safety_doc)]

pub mod elf;
mod gl;
pub mod libc;
pub mod jni;
pub mod loader;
pub mod mac;
pub mod tls;
pub mod va;
