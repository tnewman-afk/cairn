//! Cairn for Windows and Linux: the phone's notes and password vault, with local-network sync.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod app;
mod items;
mod modals;
mod notes;
mod platform;
mod settings;
mod setup_ui;
mod theme;
mod tools;
mod vault;
#[cfg(test)]
mod vault_tests;

fn main() -> eframe::Result {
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
