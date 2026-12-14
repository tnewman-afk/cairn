//! Tools: generator, password health, document dates, imports and exports.

use crate::app::{AfterVerify, App, Deferred, Modal, Nav, Page, Pane, PasswordPrompt, Purpose};
use crate::theme::{self, INK, MUTED, RED};
use crate::vault::Unlocked;
use cairn_core::{csv, tools};
use eframe::egui::{self, RichText, Ui};
use zeroize::Zeroizing;

impl App {
    pub fn tools_page(&mut self, ui: &mut Ui, v: &mut Unlocked) {
        self.header(ui, "Tools", "");
        egui::ScrollArea::vertical().auto_shrink([false, false]).show(ui, |ui| {
            ui.set_max_width(760.0);
            theme::section_label(ui, "EVERYDAY TOOLS");
            if theme::action_row(ui, "Passkeys", "Windows sign-in, phone QR and encrypted backups").clicked() {
                self.deferred.push(Deferred::Nav(Nav::Go(Page::Passkeys)));
            }
            if theme::action_row(ui, "Generator", "Passwords, passphrases and usernames").clicked() {
                self.deferred.push(Deferred::Nav(Nav::Go(Page::Generator)));
            }
            if theme::action_row(ui, "Password health", "Review reused and older passwords").clicked() {
                self.deferred.push(Deferred::Nav(Nav::Go(Page::Health)));
            }
            if theme::action_row(ui, "Document due dates", "Review upcoming expiries").clicked() {
                self.deferred.push(Deferred::Nav(Nav::Go(Page::DueDates)));
            }
            theme::section_label(ui, "PHONE & COMPUTER SYNC");
            if theme::action_row(ui, "Devices and sync", "Pair your phone over Wi-Fi and keep both up to date").clicked() {
                self.deferred.push(Deferred::Nav(Nav::Go(Page::Devices)));
            }
            theme::section_label(ui, "IMPORT & BACKUP");
            if theme::action_row(ui, "Import NordPass / browser CSV", "Preview before importing").clicked() {
                self.import_csv();
            }
            if theme::action_row(ui, "Import encrypted Cairn file", "Merge a backup or shared item").clicked()
                && let Some(bytes) = crate::app::pick_cairn_file() {
                    self.modal = Some(Modal::Password(PasswordPrompt {
                        title: "Open encrypted file".into(),
                        purpose: Purpose::ImportFile(bytes),
                        first: Zeroizing::new(String::new()),
                        second: Zeroizing::new(String::new()),
                        error: String::new(),
                        working: false,
                    }));
                }
            if theme::action_row(ui, "Save encrypted backup", "Notebook and passwords only. Back up passkeys separately.").clicked() {
                match v.backup() {
                    Ok(bytes) => self.save_file("Cairn-backup.cairn", "Cairn encrypted file", "cairn", &bytes),
                    Err(_) => self.notice("Could not create backup", "Check the vault and try again."),
                }
            }
            if theme::action_row(ui, "Export plaintext CSV", "Export unencrypted text after verification").clicked() {
                self.verify("Export plaintext secrets", AfterVerify::ExportCsv);
            }
            ui.add_space(16.0);
            theme::text(
                ui,
                "Encrypted backups open on the phone with Open encrypted backup or Import encrypted Cairn file. With sync, you rarely need them, but keep one tested copy.",
                13.0,
                MUTED,
            );
        });
    }

    fn import_csv(&mut self) {
        let Some(path) = rfd::FileDialog::new()
            .add_filter("CSV", &["csv", "txt"])
            .pick_file()
        else {
            return;
        };
        let text = match std::fs::metadata(&path) {
            Ok(m) if m.len() > 4 * 1024 * 1024 => None,
            Ok(_) => std::fs::read(&path)
                .ok()
                .and_then(|b| String::from_utf8(b).ok()),
            Err(_) => None,
        };
        let Some(text) = text.map(Zeroizing::new) else {
            self.notice("Could not read CSV", "Use a UTF-8 CSV file up to 4 MiB.");
            return;
        };
        match csv::read(&text) {
            Ok(items) => self.modal = Some(Modal::Import { items, skipped: 0 }),
            Err(e) => self.notice("Could not import CSV", e),
        }
    }

    pub fn generator_page(&mut self, ui: &mut Ui) {
        self.sub_header(ui, "Generator", "Tools");
        ui.set_max_width(640.0);
        egui::ScrollArea::vertical().show(ui, |ui| {
            ui.set_max_width(640.0);
            self.generator_ui(ui, false);
        });
    }

    /// Returns true when the person chose to use the value in the open editor.
    pub fn generator_ui(&mut self, ui: &mut Ui, in_editor: bool) -> bool {
        let g = &mut self.generator;
        let mut regenerate = g.output.is_empty();
        ui.horizontal(|ui| {
            for (i, m) in ["Password", "Passphrase", "Username"].iter().enumerate() {
                if theme::tab(ui, m, g.mode == i).clicked() && g.mode != i {
                    g.mode = i;
                    g.length = if i == 1 { "6".into() } else { "24".into() };
                    regenerate = true;
                }
            }
        });
        ui.add_space(8.0);
        if g.mode != 2 {
            theme::text(
                ui,
                if g.mode == 1 {
                    "Words (6–12)"
                } else {
                    "Characters (12–128)"
                },
                13.0,
                MUTED,
            );
            regenerate |= theme::input(ui, &mut g.length, "", false, 3).changed();
        }
        if g.mode == 0 {
            let labels = [
                "Lowercase",
                "Uppercase",
                "Digits",
                "Symbols",
                "Exclude ambiguous characters",
            ];
            for (i, l) in labels.iter().enumerate() {
                regenerate |= ui
                    .checkbox(&mut g.groups[i], RichText::new(*l).font(theme::sans(15.0)))
                    .changed();
            }
        }
        ui.add_space(10.0);
        theme::panel_frame().show(ui, |ui| {
            ui.set_width(ui.available_width());
            if g.output.is_empty() {
                theme::text(ui, "Check length and character choices.", 16.0, RED);
            } else {
                ui.add(
                    egui::Label::new(
                        RichText::new(g.output.as_str())
                            .font(theme::mono(20.0))
                            .color(INK),
                    )
                    .wrap(),
                );
            }
        });
        ui.add_space(10.0);
        let mut use_it = false;
        let mut copy = None;
        ui.horizontal(|ui| {
            if theme::primary(ui, "Generate").clicked() {
                regenerate = true;
            }
            if !g.output.is_empty() && theme::secondary(ui, "Copy generated value").clicked() {
                copy = Some(g.output.to_string());
            }
            if in_editor
                && !g.output.is_empty()
                && theme::secondary(ui, "Use as password").clicked()
            {
                use_it = true;
            }
        });
        if regenerate && !use_it {
            let n: usize = g.length.trim().parse().unwrap_or(0);
            *g.output = match g.mode {
                0 => tools::password(
                    n,
                    g.groups[0],
                    g.groups[1],
                    g.groups[2],
                    g.groups[3],
                    g.groups[4],
                ),
                1 => tools::passphrase(n),
                _ => Ok(tools::username()),
            }
            .unwrap_or_default();
        }
        if let Some(c) = copy {
            self.copy_secret(&c);
        }
        use_it
    }

    pub fn health_page(&mut self, ui: &mut Ui, v: &mut Unlocked) {
        self.sub_header(ui, "Password health", "Tools");
        theme::text(
            ui,
            "Local review flags for reuse, short/common patterns and age. No breach monitoring, strength guarantee or cracking-time estimate.",
            14.0,
            MUTED,
        );
        ui.add_space(10.0);
        let flags = tools::review(&v.notes);
        egui::ScrollArea::vertical()
            .auto_shrink([false, false])
            .show(ui, |ui| {
                ui.set_max_width(760.0);
                for (id, f) in &flags {
                    let title = v
                        .find(id)
                        .map(|n| n.display_title().to_string())
                        .unwrap_or_default();
                    if theme::action_row(ui, &title, &f.join(", ")).clicked() {
                        self.open_item(id);
                    }
                }
                if flags.is_empty() {
                    theme::text(
                        ui,
                        "No passwords were flagged by these checks.",
                        16.0,
                        MUTED,
                    );
                }
            });
    }

    pub fn due_page(&mut self, ui: &mut Ui, v: &mut Unlocked) {
        self.sub_header(ui, "Document due dates", "Tools");
        theme::text(
            ui,
            "Dates remain encrypted. This is an in-app review with no background notifications. Use YYYY-MM-DD in document expiry.",
            14.0,
            MUTED,
        );
        ui.add_space(10.0);
        let today = time::OffsetDateTime::now_utc().date();
        let fmt = time::macros::format_description!("[year]-[month]-[day]");
        egui::ScrollArea::vertical()
            .auto_shrink([false, false])
            .show(ui, |ui| {
                ui.set_max_width(760.0);
                let mut any = false;
                for n in v.notes.iter().filter(|n| {
                    n.trashed_at == 0
                        && n.kind == "document"
                        && !n.field("documentexpiry").is_empty()
                }) {
                    any = true;
                    let raw = n.field("documentexpiry");
                    let status = match time::Date::parse(raw, &fmt) {
                        Ok(d) if d < today => "Expired",
                        Ok(d) if d > today + time::Duration::days(90) => "Later",
                        Ok(_) => "Due within 90 days",
                        Err(_) => "Check date format",
                    };
                    if theme::action_row(ui, n.display_title(), &format!("{raw} · {status}"))
                        .clicked()
                    {
                        let id = n.id.clone();
                        self.open_item(&id);
                    }
                }
                if !any {
                    theme::text(ui, "No documents have an expiry date.", 16.0, MUTED);
                }
            });
    }

    fn open_item(&mut self, id: &str) {
        self.deferred
            .push(Deferred::Nav(Nav::Go(Page::Vault("all".into()))));
        self.deferred
            .push(Deferred::Nav(Nav::Pane(Pane::Detail(id.to_string()))));
    }
}
