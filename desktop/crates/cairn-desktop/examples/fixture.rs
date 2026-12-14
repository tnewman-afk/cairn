//! Native rendering smoke test. This is a separate cargo example, never linked into Cairn.
//! It always uses an isolated temporary vault, a disabled sync fixture and synthetic records.
#![allow(dead_code)]
#[path = "../src/app.rs"]
mod app;
#[path = "../src/items.rs"]
mod items;
#[path = "../src/modals.rs"]
mod modals;
#[path = "../src/notes.rs"]
mod notes;
#[path = "../src/platform.rs"]
mod platform;
#[path = "../src/settings.rs"]
mod settings;
#[path = "../src/setup_ui.rs"]
mod setup_ui;
#[path = "../src/theme.rs"]
mod theme;
#[path = "../src/tools.rs"]
mod tools;
#[path = "../src/vault.rs"]
mod vault;

use app::{App, Nav, Page, Pane};
use cairn_core::{note::Note, syncstate::SyncState};
use eframe::egui::{self, ViewportCommand};
use std::time::{Duration, Instant};
use zeroize::Zeroizing;

const FIXTURE: &str = "demo only mountain river";

struct Review {
    app: App,
    frame: usize,
    note_id: String,
    started: Instant,
}

fn capture(ctx: &egui::Context, name: &'static str) {
    ctx.request_screenshot(move |image| {
        let [w, h] = image.size;
        let mut pixels = format!("P6\n{w} {h}\n255\n").into_bytes();
        for p in &image.pixels {
            pixels.extend_from_slice(&p.to_array()[..3]);
        }
        std::fs::write(format!("target/fixture/{name}.ppm"), pixels).unwrap();
    });
}

impl eframe::App for Review {
    fn ui(&mut self, ui: &mut egui::Ui, frame: &mut eframe::Frame) {
        let ctx = ui.ctx().clone();
        assert!(
            self.started.elapsed() < Duration::from_secs(60),
            "fixture timeout"
        );
        self.app.ui(ui, frame);
        if self.app.gate.busy {
            ctx.request_repaint();
            return;
        }
        let app = &mut self.app;
        match self.frame {
            3 => capture(&ctx, "locked"),
            5 | 52 => {
                *app.gate.password = FIXTURE.into();
                app.submit_gate(false);
            }
            7 => {
                assert!(app.unlocked());
                app.navigate(Nav::Go(Page::Vault("all".into())));
                app.navigate(Nav::Pane(Pane::Detail(self.note_id.clone())));
            }
            12 => capture(&ctx, "vault-wide"),
            14 => app.navigate(Nav::Go(Page::Notes)),
            15 => app.navigate(Nav::Note(Some(self.note_id.clone()))),
            20 => capture(&ctx, "notes-wide"),
            22 => ctx.send_viewport_cmd(ViewportCommand::InnerSize(egui::vec2(560.0, 680.0))),
            29 => capture(&ctx, "notes-narrow"),
            31 => app.navigate(Nav::Go(Page::Vault("all".into()))),
            35 => capture(&ctx, "vault-narrow"),
            36 => app.toggle_sections(false),
            42 => capture(&ctx, "drawer"),
            44 => {
                app.toggle_sections(false);
                app.navigate(Nav::Go(Page::Notes));
                app.navigate(Nav::Note(Some(self.note_id.clone())));
                let n = app.note.as_mut().unwrap();
                n.body.push_str("\nFixture retention check");
                n.dirty_at = Some(Instant::now());
            }
            45 => app.lock(),
            50 => assert!(!app.unlocked() && app.note.is_none()),
            55 => {
                assert!(app.unlocked());
                assert!(
                    app.shared
                        .lock()
                        .unwrap()
                        .as_ref()
                        .unwrap()
                        .find(&self.note_id)
                        .unwrap()
                        .body
                        .ends_with("Fixture retention check")
                );
                app.lock();
                println!("PASS native unlock, detail, editor, drawer, lock and encrypted reopen");
                // Render first launch against a second, empty directory.
                app.paths.dir.push("fresh");
                ctx.send_viewport_cmd(ViewportCommand::InnerSize(egui::vec2(920.0, 710.0)));
            }
            62 => capture(&ctx, "welcome"),
            63 => app.gate.create_new = true,
            68 => capture(&ctx, "create"),
            71 => {
                ctx.send_viewport_cmd(ViewportCommand::Close);
            }
            _ => (),
        }
        self.frame += 1;
        ctx.request_repaint_after(Duration::from_millis(55));
    }
}

fn main() -> eframe::Result {
    let dir = tempfile::tempdir().unwrap();
    // Single-threaded startup, before eframe or an app worker can read the environment.
    unsafe {
        std::env::set_var("CAIRN_DATA_DIR", dir.path());
    }
    let paths = vault::Paths::locate();
    assert_eq!(paths.dir, dir.path());
    std::fs::create_dir_all("target/fixture").unwrap();
    let opened = vault::open(Zeroizing::new(FIXTURE.into()), None).unwrap();
    let mut vault = vault::Unlocked::new(&paths, opened, None).unwrap();
    let mut state = SyncState::generate("Fixture");
    state.enabled = false;
    vault.save_sync_state(&state).unwrap();
    let mut note_id = String::new();
    for (kind, title, body) in [
        (
            "note",
            "Coastal walk",
            "Meet at the old lighthouse at nine.\n\nFollow the north path past the cliffs. Bring a flask, the paper map and a raincoat.\n\nLunch at the harbour café.",
        ),
        ("note", "Reading list", "Field guides and local history"),
        ("note", "Garden journal", "Plant rosemary by the south wall"),
        ("login", "Library account", ""),
        ("card", "Travel card", ""),
        ("identity", "Local membership", ""),
    ] {
        let mut n = Note::new(kind);
        n.title = title.into();
        n.body = body.into();
        if note_id.is_empty() {
            note_id = n.id.clone();
            n.pinned = true;
        }
        vault.upsert(n).unwrap();
    }
    drop(vault);
    let options = eframe::NativeOptions {
        viewport: egui::ViewportBuilder::default()
            .with_title("Cairn • synthetic review")
            .with_inner_size([1320.0, 780.0])
            .with_min_inner_size([520.0, 560.0])
            .with_icon(theme::window_icon()),
        ..Default::default()
    };
    eframe::run_native(
        "Cairn fixture",
        options,
        Box::new(move |cc| {
            Ok(Box::new(Review {
                app: App::new(cc),
                frame: 0,
                note_id,
                started: Instant::now(),
            }))
        }),
    )
}
