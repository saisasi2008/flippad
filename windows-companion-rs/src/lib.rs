//! FlipPad Windows Companion library.
//!
//! Pure-Rust parity implementation of the FlipPad companion server, crypto
//! layer, wire protocol, QR generator, Win32 input injector, device registry,
//! and system tray host.

pub mod crypto;
pub mod dsu;
pub mod input;
pub mod protocol;
pub mod qr;
pub mod registry;
pub mod server;
pub mod tls;
pub mod tray;
pub mod updater;
pub mod usb_aoa;
