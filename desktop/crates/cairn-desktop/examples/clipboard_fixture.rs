//! Opt-in native clipboard smoke. Only run on a test desktop with an empty clipboard.
//! Does not dump contents. Aborts if the clipboard is occupied or changes during the test.
#[cfg(windows)]
#[allow(dead_code)]
#[path = "../src/platform.rs"]
mod platform;

#[cfg(windows)]
fn main() {
    use std::time::Duration;
    #[link(name = "user32")]
    unsafe extern "system" {
        fn CountClipboardFormats() -> i32;
        fn GetClipboardSequenceNumber() -> u32;
        fn IsClipboardFormatAvailable(format: u32) -> i32;
        fn RegisterClipboardFormatW(name: *const u16) -> u32;
    }

    let mut clip = platform::Clipboard::new(true);
    assert_eq!(
        unsafe { CountClipboardFormats() },
        0,
        "Use an empty test clipboard"
    );
    let sample = "Fixture only\nCafé at noon";
    assert!(clip.copy(sample));
    let sequence = unsafe { GetClipboardSequenceNumber() };
    for flag in ["CanIncludeInClipboardHistory", "CanUploadToCloudClipboard"] {
        let name: Vec<_> = flag.encode_utf16().chain([0]).collect();
        let id = unsafe { RegisterClipboardFormatW(name.as_ptr()) };
        assert!(id != 0 && unsafe { IsClipboardFormatAvailable(id) } != 0);
    }
    assert_eq!(unsafe { GetClipboardSequenceNumber() }, sequence);
    let mut native = arboard::Clipboard::new().unwrap();
    assert!(native.get_text().is_ok_and(|text| text == sample));
    drop(native);
    println!("PASS Windows multiline Unicode round trip, history and cloud format markers");
    std::thread::sleep(Duration::from_secs(31));
    assert_eq!(
        unsafe { GetClipboardSequenceNumber() },
        sequence,
        "Clipboard changed, stop"
    );
    assert!(clip.tick().is_none());
    assert_eq!(unsafe { CountClipboardFormats() }, 0);
    println!("PASS owned clipboard expired");
}

#[cfg(not(windows))]
fn main() {
    println!("Requires a Windows test desktop");
}
