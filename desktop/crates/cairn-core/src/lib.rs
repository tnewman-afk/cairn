//! Cairn's vault format, password tools and local-network sync, shared by the desktop app.
//! Everything here is byte-compatible with the Android app in `app/`.

pub mod bluetooth;
pub mod bundle;
pub mod channel;
pub mod codec;
pub mod crypto;
pub mod csv;
pub mod discovery;
pub mod files;
pub mod hub;
pub mod merge;
pub mod note;
pub mod otpauth;
pub mod setup;
pub mod store;
pub mod syncstate;
pub mod tools;
pub mod totp;
pub mod usb;
pub mod wire;
