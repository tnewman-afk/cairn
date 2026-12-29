//! Native rendering smoke test. This is a separate cargo example, never linked into Cairn.
//! It always uses an isolated temporary vault, a disabled sync fixture and synthetic records.
#![allow(dead_code)]
#[path = "../src/app.rs"]
mod app;
#[path = "../src/codes.rs"]
mod codes;
#[cfg(windows)]
#[path = "../src/ctap.rs"]
mod ctap;
#[path = "../src/files_ui.rs"]
mod files_ui;
#[path = "../src/items.rs"]
mod items;
#[path = "../src/jobs.rs"]
mod jobs;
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
#[path = "../src/qr.rs"]
mod qr;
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

/// Renders every main screen of the made-up vault from cairn-core's `demo` example:
/// `cargo run --example fixture -- --demo <directory> [dark]`.
struct Tour {
    app: App,
    step: usize,
    wait: usize,
    started: Instant,
    suffix: &'static str,
}

impl Tour {
    fn id(&self, kind: &str, title: &str) -> String {
        let g = self.app.shared.lock().unwrap();
        let notes = &g.as_ref().unwrap().notes;
        let found = notes.iter().find(|n| n.kind == kind && n.title == title);
        found.expect("demo item").id.clone()
    }
}

impl eframe::App for Tour {
    fn ui(&mut self, ui: &mut egui::Ui, frame: &mut eframe::Frame) {
        let ctx = ui.ctx().clone();
        assert!(self.started.elapsed() < Duration::from_secs(60), "timeout");
        self.app.ui(ui, frame);
        ctx.request_repaint_after(Duration::from_millis(30));
        if self.app.gate.busy {
            return;
        }
        if !self.app.unlocked() {
            *self.app.gate.password = FIXTURE.into();
            self.app.submit_gate(false);
            return;
        }
        const SHOTS: [&str; 13] = [
            "vault",
            "login",
            "codes",
            "code",
            "edit",
            "add-code",
            "devices",
            "settings",
            "generator",
            "health",
            "tools",
            "notes",
            "narrow",
        ];
        self.wait += 1;
        if self.wait == 8 {
            let name = format!("{}{}", SHOTS[self.step], self.suffix);
            capture(&ctx, name.leak());
        }
        if self.wait < 12 && self.step > 0 || self.wait < 9 {
            return;
        }
        self.wait = 0;
        self.step += 1;
        let go = |app: &mut App, page| app.navigate(Nav::Go(page));
        let app = &mut self.app;
        match self.step {
            1 => {
                let id = self.id("login", "Northbank");
                self.app.navigate(Nav::Pane(Pane::Detail(id)));
            }
            2 => go(app, Page::Codes),
            3 => {
                let id = self.id("authenticator", "Forge");
                self.app.navigate(Nav::Pane(Pane::Detail(id)));
            }
            4 => {
                go(app, Page::Vault("login".into()));
                let id = self.id("login", "Forge");
                self.app.navigate(Nav::Pane(Pane::Edit(id)));
            }
            5 => {
                go(app, Page::Codes);
                app.modal = Some(app::Modal::AddCode { record: None });
            }
            6 => {
                app.modal = None;
                go(app, Page::Devices);
            }
            7 => go(app, Page::Settings),
            8 => go(app, Page::Generator),
            9 => go(app, Page::Health),
            10 => go(app, Page::Tools),
            11 => {
                go(app, Page::Notes);
                let id = self.id("note", "Weekend walk");
                self.app.navigate(Nav::Note(Some(id)));
            }
            12 => {
                go(app, Page::Vault("all".into()));
                ctx.send_viewport_cmd(ViewportCommand::InnerSize(egui::vec2(560.0, 720.0)));
            }
            _ => {
                ctx.send_viewport_cmd(ViewportCommand::Close);
                self.step = 12;
            }
        }
    }
}

/// Draws a setup QR code in a window and checks that it is found on the real screen:
/// `cargo run --example fixture -- --screen`. The capture is never saved.
#[cfg(windows)]
struct ScreenCheck(usize);

#[cfg(windows)]
impl eframe::App for ScreenCheck {
    fn ui(&mut self, ui: &mut egui::Ui, _: &mut eframe::Frame) {
        let address = "otpauth://totp/Screen:me?secret=JBSWY3DPEHPK3PXP&issuer=Screen";
        egui::CentralPanel::default().show(ui, |ui| {
            qr::draw(ui, address, 360.0);
        });
        self.0 += 1;
        if self.0 == 25 {
            match qr::from_screen() {
                Ok((found, _)) => {
                    println!("PASS found {}", found.iter().any(|a| a.issuer == "Screen"))
                }
                Err(e) => println!("FAIL {e}"),
            }
            ui.ctx().send_viewport_cmd(ViewportCommand::Close);
        }
        ui.ctx().request_repaint_after(Duration::from_millis(40));
    }
}

/// Pairs an empty desktop vault with a phone or emulator that dials the printed port, then shows
/// the result: `cargo run --example fixture -- --sync [seconds]`.
struct Pairing {
    app: App,
    started: Instant,
    limit: u64,
    told: bool,
    shots: usize,
    settled: Option<Instant>,
}

impl eframe::App for Pairing {
    fn ui(&mut self, ui: &mut egui::Ui, frame: &mut eframe::Frame) {
        let ctx = ui.ctx().clone();
        self.app.ui(ui, frame);
        ctx.request_repaint_after(Duration::from_millis(60));
        if self.app.gate.busy {
            return;
        }
        if !self.app.unlocked() {
            *self.app.gate.password = FIXTURE.into();
            self.app.submit_gate(false);
            return;
        }
        let Some(hub) = self.app.hub.clone() else {
            return;
        };
        if !self.told {
            self.told = true;
            hub.open_pairing();
            println!("PORT {}", hub.port());
            self.app.navigate(Nav::Go(Page::Devices));
        }
        if let Some(app::Modal::Pair { conn, code, .. }) = &self.app.modal {
            println!("CODE {code}");
            hub.answer(*conn, true);
            self.app.modal = None;
        }
        let waiting = {
            let g = self.app.shared.lock().unwrap();
            let v = g.as_ref().unwrap();
            let refs = cairn_core::files::refs(&v.notes);
            v.notes.len() < 5 || refs.iter().any(|r| !v.files.has(r))
        };
        if !waiting && self.app.sync.state == app::SyncState::Synced && self.settled.is_none() {
            self.settled = Some(Instant::now());
            println!("SYNCED {:?}", self.app.sync.title);
            for a in hub.activity() {
                println!("  {}", a.text);
            }
        }
        if let Some(at) = self.settled {
            let due = [1, 2, 4];
            if self.shots < 3 && at.elapsed().as_secs() >= due[self.shots] {
                match self.shots {
                    0 => capture(&ctx, "sync-page"),
                    1 => self.app.navigate(Nav::Go(Page::Vault("login".into()))),
                    _ => capture(&ctx, "sync-vault"),
                }
                self.shots += 1;
            }
        }
        if self.started.elapsed().as_secs() > self.limit {
            ctx.send_viewport_cmd(ViewportCommand::Close);
        }
    }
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
    #[cfg(windows)]
    if std::env::args().nth(1).as_deref() == Some("--screen") {
        return eframe::run_native(
            "Cairn screen check",
            eframe::NativeOptions {
                viewport: egui::ViewportBuilder::default()
                    .with_inner_size([400.0, 400.0])
                    .with_always_on_top(),
                ..Default::default()
            },
            Box::new(|_| Ok(Box::new(ScreenCheck(0)))),
        );
    }
    let paths = vault::Paths::locate();
    assert_eq!(paths.dir, dir.path());
    std::fs::create_dir_all("target/fixture").unwrap();
    let args: Vec<String> = std::env::args().collect();
    if args.get(1).map(String::as_str) == Some("--demo") {
        let from = std::path::Path::new(&args[2]);
        std::fs::copy(from.join("vault.cairn"), paths.dir.join("vault.cairn")).unwrap();
        std::fs::create_dir_all(paths.dir.join("files")).unwrap();
        for f in std::fs::read_dir(from.join("files")).unwrap().flatten() {
            std::fs::copy(f.path(), paths.dir.join("files").join(f.file_name())).unwrap();
        }
        let dark = args.get(3).is_some_and(|a| a == "dark");
        let mut settings = vault::Settings::load(&paths);
        settings.dark = Some(dark);
        settings.save(&paths);
        let options = eframe::NativeOptions {
            viewport: egui::ViewportBuilder::default().with_inner_size([1320.0, 800.0]),
            ..Default::default()
        };
        return eframe::run_native(
            "Cairn demo",
            options,
            Box::new(move |cc| {
                let mut app = App::new(cc);
                app.page = Page::Vault("all".into());
                Ok(Box::new(Tour {
                    app,
                    step: 0,
                    wait: 0,
                    started: Instant::now(),
                    suffix: if dark { "-dark" } else { "" },
                }))
            }),
        );
    }
    if args.get(1).map(String::as_str) == Some("--sync") {
        let opened = vault::open(Zeroizing::new(FIXTURE.into()), None).unwrap();
        drop(vault::Unlocked::new(&paths, opened, None).unwrap());
        let limit = args.get(2).and_then(|s| s.parse().ok()).unwrap_or(50);
        let options = eframe::NativeOptions {
            viewport: egui::ViewportBuilder::default().with_inner_size([1320.0, 860.0]),
            ..Default::default()
        };
        return eframe::run_native(
            "Cairn sync check",
            options,
            Box::new(move |cc| {
                Ok(Box::new(Pairing {
                    app: App::new(cc),
                    started: Instant::now(),
                    limit,
                    told: false,
                    shots: 0,
                    settled: None,
                }))
            }),
        );
    }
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
