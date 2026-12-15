//! Native rendering smoke test. This is a separate cargo example, never linked into Cairn.
//! It always uses an isolated temporary vault, a disabled sync fixture and synthetic records.
#![allow(dead_code)]
#[path = "../src/app.rs"]
mod app;
#[cfg(windows)]
#[path = "../src/ctap.rs"]
mod ctap;
#[path = "../src/items.rs"]
mod items;
#[path = "../src/keyring.rs"]
mod keyring;
#[path = "../src/modals.rs"]
mod modals;
#[path = "../src/notes.rs"]
mod notes;
#[path = "../src/passkeys.rs"]
mod passkeys;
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
#[cfg(windows)]
#[path = "../src/winpass.rs"]
mod winpass;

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
            5 | 68 => {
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
            21 => {
                app.navigate(Nav::Go(Page::Folders));
            }
            22 => capture(&ctx, "folders"),
            23 => app.navigate(Nav::Go(Page::Tools)),
            24 => capture(&ctx, "tools"),
            25 => app.navigate(Nav::Go(Page::Settings)),
            26 => capture(&ctx, "settings"),
            27 => app.navigate(Nav::Go(Page::Devices)),
            28 => capture(&ctx, "devices"),
            29 => app.navigate(Nav::Go(Page::Codes)),
            30 => capture(&ctx, "codes"),
            31 => app.navigate(Nav::Go(Page::Health)),
            32 => capture(&ctx, "health"),
            33 => app.navigate(Nav::Go(Page::DueDates)),
            34 => capture(&ctx, "documents"),
            35 => app.navigate(Nav::Go(Page::Generator)),
            36 => capture(&ctx, "generator"),
            37 => {
                app.navigate(Nav::Go(Page::Notes));
                app.navigate(Nav::Note(Some(self.note_id.clone())));
            }
            38 => ctx.send_viewport_cmd(ViewportCommand::InnerSize(egui::vec2(560.0, 680.0))),
            42 => capture(&ctx, "notes-narrow"),
            43 => app.navigate(Nav::Go(Page::Passkeys)),
            46 => capture(&ctx, "passkeys"),
            47 => app.navigate(Nav::Go(Page::Vault("all".into()))),
            51 => capture(&ctx, "vault-narrow"),
            52 => app.toggle_sections(false),
            58 => capture(&ctx, "drawer"),
            60 => {
                app.toggle_sections(false);
                app.navigate(Nav::Go(Page::Notes));
                app.navigate(Nav::Note(Some(self.note_id.clone())));
                let n = app.note.as_mut().unwrap();
                n.body.push_str("\nFixture retention check");
                n.dirty_at = Some(Instant::now());
            }
            61 => app.lock(),
            66 => assert!(!app.unlocked() && app.note.is_none()),
            71 => {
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
            78 => capture(&ctx, "welcome"),
            79 => app.gate.create_new = true,
            84 => capture(&ctx, "create"),
            87 => {
                ctx.send_viewport_cmd(ViewportCommand::Close);
            }
            _ => (),
        }
        self.frame += 1;
        ctx.request_repaint_after(Duration::from_millis(55));
    }
}

#[cfg(windows)]
#[path = "support/quick_review.rs"]
mod quick_review;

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
        if kind == "login" {
            n.set_field("username", "alex@example.test".into());
            n.change_password("synthetic fixture only");
            n.set_field("totp", "JBSWY3DPEHPK3PXP".into());
        }
        n.body = body.into();
        if note_id.is_empty() {
            note_id = n.id.clone();
            n.pinned = true;
        }
        vault.upsert(n).unwrap();
    }
    #[cfg(windows)]
    if std::env::args().nth(1).as_deref() == Some("--quick") {
        drop(vault);
        return quick_review::run(&paths);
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
