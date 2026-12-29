//! Cairn for Windows and Linux: the phone's notes and password vault, with local-network sync.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod app;
mod codes;
#[cfg(any(windows, test))]
mod ctap;
mod files_ui;
mod items;
mod jobs;
mod keyring;
mod modals;
mod notes;
mod passkeys;
mod platform;
mod qr;
mod settings;
mod setup_ui;
mod theme;
mod tools;
mod vault;
#[cfg(test)]
mod vault_tests;
#[cfg(windows)]
mod winpass;

fn main() -> eframe::Result {
    #[cfg(windows)]
    if std::env::args_os()
        .nth(1)
        .is_some_and(|v| v == "--cairn-provider")
    {
        return winpass::run();
    }
    let options = eframe::NativeOptions {
        viewport: eframe::egui::ViewportBuilder::default()
            .with_title("Cairn")
            .with_app_id("app.cairn.desktop")
            .with_inner_size([1120.0, 720.0])
            .with_min_inner_size([520.0, 560.0])
            .with_icon(theme::window_icon()),
        ..Default::default()
    };
    eframe::run_native(
        "Cairn",
        options,
        Box::new(|cc| Ok(Box::new(app::App::new(cc)))),
    )
}
