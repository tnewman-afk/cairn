//! Operating-system protections: keep the window out of screenshots and screen sharing, notice
//! when the session locks, and handle sensitive clipboard copies.

use std::time::{Duration, Instant};

/// Asks Windows to leave this window out of screenshots, recordings and screen sharing, like the
/// phone's FLAG_SECURE. Other platforms have no equivalent; the call does nothing there.
#[allow(unused_variables)]
pub fn protect_window(frame: &eframe::Frame) {
    // Debug builds can opt out so automated screenshots of the interface work.
    if cfg!(debug_assertions) && std::env::var_os("CAIRN_ALLOW_CAPTURE").is_some() {
        return;
    }
    #[cfg(windows)]
    {
        use raw_window_handle::{HasWindowHandle, RawWindowHandle};
        if let Ok(h) = frame.window_handle()
            && let RawWindowHandle::Win32(w) = h.as_raw()
        {
            unsafe {
                windows_sys::Win32::UI::WindowsAndMessaging::SetWindowDisplayAffinity(
                    w.hwnd.get() as _,
                    windows_sys::Win32::UI::WindowsAndMessaging::WDA_EXCLUDEFROMCAPTURE,
                );
            }
        }
    }
}

/// True while the Windows session is locked (the secure desktop owns input).
pub fn session_locked() -> bool {
    #[cfg(windows)]
    unsafe {
        use windows_sys::Win32::System::StationsAndDesktops::{
            CloseDesktop, DESKTOP_SWITCHDESKTOP, OpenInputDesktop,
        };
        let desk = OpenInputDesktop(0, 0, DESKTOP_SWITCHDESKTOP);
        if desk.is_null() {
            return true;
        }
        CloseDesktop(desk);
        false
    }
    #[cfg(not(windows))]
    false
}

/// Copies a secret and clears it after 30 seconds if the clipboard still holds this copy.
pub struct Clipboard {
    copied: Option<(blake_like::Digest, Instant)>,
    pub warned: bool,
}

mod blake_like {
    use sha2::{Digest as _, Sha256};
    pub type Digest = [u8; 32];
    pub fn of(s: &str) -> Digest {
        Sha256::digest([b"cairn-clip".as_slice(), s.as_bytes()].concat()).into()
    }
}

const CLEAR_AFTER: Duration = Duration::from_secs(30);

impl Clipboard {
    pub fn new(warned: bool) -> Clipboard {
        Clipboard {
            copied: None,
            warned,
        }
    }

    pub fn copy(&mut self, value: &str) -> bool {
        let Ok(mut c) = arboard::Clipboard::new() else {
            return false;
        };
        let set = c.set();
        #[cfg(windows)]
        let set = {
            use arboard::SetExtWindows;
            set.exclude_from_history().exclude_from_cloud()
        };
        #[cfg(all(unix, not(target_os = "macos")))]
        let set = {
            use arboard::SetExtLinux;
            set.exclude_from_history()
        };
        if set.text(value.to_string()).is_ok() {
            self.copied = Some((blake_like::of(value), Instant::now()));
            true
        } else {
            false
        }
    }

    /// Call regularly. Returns how long until the next check is needed.
    pub fn tick(&mut self) -> Option<Duration> {
        let (digest, at) = self.copied?;
        let elapsed = at.elapsed();
        if elapsed < CLEAR_AFTER {
            return Some(CLEAR_AFTER - elapsed);
        }
        self.clear_own(digest);
        None
    }

    fn clear_own(&mut self, digest: blake_like::Digest) {
        self.copied = None;
        if let Ok(mut c) = arboard::Clipboard::new() {
            // Leave anything copied later by another app alone.
            if c.get_text()
                .map(|t| blake_like::of(&t) == digest)
                .unwrap_or(false)
            {
                let _ = c.clear();
            }
        }
    }

    pub fn clear_now(&mut self) {
        if let Some((d, _)) = self.copied {
            self.clear_own(d);
        }
    }
}
