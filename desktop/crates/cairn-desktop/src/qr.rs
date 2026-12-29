//! Reads login-code QR codes from the screen, a picture file or a copied picture, and draws them.
//! Pictures stay in memory and are dropped as soon as they have been read.

use cairn_core::otpauth::{self, Account};
use eframe::egui;
use zeroize::Zeroizing;

/// Accounts found, and how many entries use a kind of code Cairn does not support.
pub type Found = (Vec<Account>, usize);

fn texts(grey: &image::GrayImage) -> Vec<Zeroizing<String>> {
    let read = |img: &image::GrayImage| -> Vec<Zeroizing<String>> {
        rqrr::PreparedImage::prepare(img.clone())
            .detect_grids()
            .into_iter()
            .filter_map(|g| g.decode().ok())
            .map(|(_, text)| Zeroizing::new(text))
            .collect()
    };
    let found = read(grey);
    if !found.is_empty() {
        return found;
    }
    // Dark pages often show light codes on a dark background.
    let mut inverted = grey.clone();
    image::imageops::invert(&mut inverted);
    let found = read(&inverted);
    if !found.is_empty() || grey.width().max(grey.height()) > 1600 {
        return found;
    }
    // Small screenshots read better enlarged.
    let (w, h) = (grey.width() * 2, grey.height() * 2);
    read(&image::imageops::resize(
        grey,
        w,
        h,
        image::imageops::FilterType::Triangle,
    ))
}

/// Keeps the codes that set up login codes. Other QR codes in view are ignored.
fn accounts(texts: Vec<Zeroizing<String>>) -> Result<Found, String> {
    if texts.is_empty() {
        return Err("No QR code was found. Make it larger or fully visible and try again.".into());
    }
    let (mut out, mut skipped, mut problem) = (Vec::new(), 0, None);
    for t in &texts {
        if otpauth::is_migration(t) {
            match otpauth::migration(t) {
                Ok(m) => {
                    out.extend(m.accounts);
                    skipped += m.skipped;
                }
                Err(e) => problem = Some(e),
            }
        } else if otpauth::is_address(t) {
            match Account::parse(t) {
                Ok(a) => out.push(a),
                Err(e) => problem = Some(e),
            }
        }
    }
    if out.is_empty() && skipped == 0 {
        return Err(problem.unwrap_or_else(|| "That QR code is not for login codes".into()) + ".");
    }
    Ok((out, skipped))
}

pub fn from_picture(bytes: &[u8]) -> Result<Found, String> {
    let picture =
        image::load_from_memory(bytes).map_err(|_| "This is not a picture Cairn can read.")?;
    // Transparent pictures expect a white page behind them.
    let mut rgba = picture.to_rgba8();
    for p in rgba.pixels_mut() {
        if p.0[3] < 128 {
            p.0 = [255; 4];
        }
    }
    accounts(texts(&image::DynamicImage::ImageRgba8(rgba).to_luma8()))
}

pub fn from_clipboard() -> Result<Found, String> {
    let mut clipboard =
        arboard::Clipboard::new().map_err(|_| "The clipboard is unavailable. Try again.")?;
    if let Ok(picture) = clipboard.get_image() {
        let rgba = image::RgbaImage::from_raw(
            picture.width as u32,
            picture.height as u32,
            picture.bytes.into_owned(),
        )
        .ok_or("The copied picture could not be read.")?;
        return accounts(texts(&image::DynamicImage::ImageRgba8(rgba).to_luma8()));
    }
    let text = Zeroizing::new(clipboard.get_text().unwrap_or_default());
    if otpauth::is_address(&text) || otpauth::is_migration(&text) {
        return accounts(vec![text]);
    }
    Err("Copy a picture of the QR code first, for example with Win+Shift+S.".into())
}

/// Looks for a code on every monitor. Cairn's own window never appears in the capture.
#[cfg(windows)]
pub fn from_screen() -> Result<Found, String> {
    accounts(texts(&capture()?))
}

#[cfg(windows)]
fn capture() -> Result<image::GrayImage, String> {
    use windows_sys::Win32::Graphics::Gdi::*;
    use windows_sys::Win32::UI::WindowsAndMessaging::*;
    let failed = || "The screen could not be read. Try a screenshot instead.".to_string();
    unsafe {
        let (x, y) = (
            GetSystemMetrics(SM_XVIRTUALSCREEN),
            GetSystemMetrics(SM_YVIRTUALSCREEN),
        );
        let (w, h) = (
            GetSystemMetrics(SM_CXVIRTUALSCREEN),
            GetSystemMetrics(SM_CYVIRTUALSCREEN),
        );
        if w <= 0 || h <= 0 {
            return Err(failed());
        }
        let screen = GetDC(std::ptr::null_mut());
        let memory = CreateCompatibleDC(screen);
        let bitmap = CreateCompatibleBitmap(screen, w, h);
        let old = SelectObject(memory, bitmap as _);
        let copied = BitBlt(memory, 0, 0, w, h, screen, x, y, SRCCOPY) != 0;
        SelectObject(memory, old);
        let mut info: BITMAPINFO = std::mem::zeroed();
        info.bmiHeader.biSize = size_of::<BITMAPINFOHEADER>() as u32;
        info.bmiHeader.biWidth = w;
        info.bmiHeader.biHeight = -h; // Top row first.
        info.bmiHeader.biPlanes = 1;
        info.bmiHeader.biBitCount = 32;
        let mut pixels = Zeroizing::new(vec![0u8; w as usize * h as usize * 4]);
        let lines = GetDIBits(
            screen,
            bitmap,
            0,
            h as u32,
            pixels.as_mut_ptr() as _,
            &mut info,
            DIB_RGB_COLORS,
        );
        DeleteObject(bitmap as _);
        DeleteDC(memory);
        ReleaseDC(std::ptr::null_mut(), screen);
        if !copied || lines != h {
            return Err(failed());
        }
        let grey = pixels
            .as_chunks::<4>()
            .0
            .iter()
            .map(|p| ((p[0] as u32 * 29 + p[1] as u32 * 150 + p[2] as u32 * 77) >> 8) as u8)
            .collect();
        image::GrayImage::from_raw(w as u32, h as u32, grey).ok_or_else(failed)
    }
}

/// Draws a QR code, always dark on white so cameras can read it.
pub fn draw(ui: &mut egui::Ui, text: &str, side: f32) -> bool {
    let Ok(code) = qrcode::QrCode::new(text.as_bytes()) else {
        return false;
    };
    let n = code.width();
    let (rect, _) = ui.allocate_exact_size(egui::Vec2::splat(side), egui::Sense::hover());
    ui.painter().rect_filled(rect, 10.0, egui::Color32::WHITE);
    let cell = side / (n as f32 + 8.0);
    for (i, c) in code.to_colors().iter().enumerate() {
        if *c == qrcode::Color::Dark {
            let at = rect.min + egui::vec2((i % n) as f32 + 4.0, (i / n) as f32 + 4.0) * cell;
            ui.painter().rect_filled(
                egui::Rect::from_min_size(at, egui::Vec2::splat(cell + 0.4)),
                0.0,
                egui::Color32::BLACK,
            );
        }
    }
    true
}

#[cfg(test)]
mod tests {
    use super::*;

    fn picture(text: &str, cell: u32, dark: u8, light: u8) -> Vec<u8> {
        let code = qrcode::QrCode::new(text.as_bytes()).unwrap();
        let n = code.width() as u32;
        let colours = code.to_colors();
        let img = image::GrayImage::from_fn((n + 8) * cell, (n + 8) * cell, |x, y| {
            let (cx, cy) = (x / cell, y / cell);
            let inside = (4..n + 4).contains(&cx) && (4..n + 4).contains(&cy);
            let is_dark =
                inside && colours[((cy - 4) * n + cx - 4) as usize] == qrcode::Color::Dark;
            image::Luma([if is_dark { dark } else { light }])
        });
        let mut out = std::io::Cursor::new(Vec::new());
        img.write_to(&mut out, image::ImageFormat::Png).unwrap();
        out.into_inner()
    }

    #[test]
    fn reads_setup_codes_from_pictures() {
        let address = "otpauth://totp/Forge:me@example.com?secret=JBSWY3DPEHPK3PXP&issuer=Forge";
        for (cell, dark, light) in [(6, 0, 255), (2, 20, 235), (6, 255, 15)] {
            let (found, _) = from_picture(&picture(address, cell, dark, light)).unwrap();
            assert_eq!(found[0].issuer, "Forge");
            assert_eq!(&*found[0].secret, "JBSWY3DPEHPK3PXP");
        }
        assert!(from_picture(&picture("https://example.com", 6, 0, 255)).is_err());
        assert!(from_picture(b"not a picture").is_err());
    }
}
