//! Tools: generator, password health, document dates, imports and exports.

use crate::app::{AfterVerify, App, Deferred, Modal, Nav, Page, Pane};
use crate::theme::{self, colour};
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
            let flagged = tools::review(&v.notes).len();
            let health = if flagged == 0 { "Nothing to fix right now".to_string() } else { format!("{flagged} to review") };
            if theme::action_row(ui, "Password health", &health).clicked() {
                self.deferred.push(Deferred::Nav(Nav::Go(Page::Health)));
            }
            if theme::action_row(ui, "Document due dates", "Review upcoming expiries").clicked() {
                self.deferred.push(Deferred::Nav(Nav::Go(Page::DueDates)));
            }
            theme::section_label(ui, "PHONE & COMPUTER SYNC");
            if theme::action_row(ui, "Devices and sync", "Keep your phone and computer in step over Wi-Fi, a USB cable or Bluetooth").clicked() {
                self.deferred.push(Deferred::Nav(Nav::Go(Page::Devices)));
            }
            theme::section_label(ui, "IMPORT & BACKUP");
            if theme::action_row(ui, "Import NordPass / browser CSV", "Preview before importing").clicked() {
                self.import_csv();
            }
            if theme::action_row(ui, "Import encrypted Cairn file", "Merge a backup or shared item").clicked() {
                self.deferred.push(Deferred::ReadFile);
            }
            if theme::action_row(ui, "Save encrypted backup", &self.backup_note(v)).clicked() {
                self.deferred.push(Deferred::Backup);
            }
            if theme::action_row(ui, "Export plaintext CSV", "Export unencrypted text after verification").clicked() {
                self.verify("Export plaintext secrets", AfterVerify::ExportCsv);
            }
            ui.add_space(16.0);
            theme::text(
                ui,
                "Encrypted backups open on the phone with Open encrypted backup or Import encrypted Cairn file. With sync, you rarely need them, but keep one tested copy.",
                13.0,
                colour::muted(),
            );
        });
    }

    fn backup_note(&self, v: &Unlocked) -> String {
        let files = cairn_core::files::refs(&v.notes);
        let size: u64 = files.iter().map(|r| r.size).sum();
        let what = if files.is_empty() {
            "Everything in your vault in one encrypted file".to_string()
        } else {
            format!(
                "Everything in your vault, with {} ({})",
                crate::items::plural(files.len(), "file"),
                cairn_core::files::readable(size)
            )
        };
        let days = (cairn_core::note::now_ms() / 1000 - self.settings.last_backup) / 86_400;
        let when = match (self.settings.last_backup, days) {
            (0, _) => "No backup saved from this computer yet".to_string(),
            (_, 0) => "Last saved today".to_string(),
            (_, 1) => "Last saved yesterday".to_string(),
            (_, d) => format!("Last saved {d} days ago"),
        };
        format!("{what}. {when}.")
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
                    g.length = if i == 1 { 6 } else { 20 };
                    regenerate = true;
                }
            }
        });
        ui.add_space(8.0);
        if g.mode != 2 {
            let (range, unit) = if g.mode == 1 {
                (6..=12, "words")
            } else {
                (12..=64, "characters")
            };
            ui.horizontal(|ui| {
                ui.spacing_mut().slider_width = (ui.available_width() - 150.0).max(140.0);
                regenerate |= ui
                    .add(egui::Slider::new(&mut g.length, range).show_value(false))
                    .changed();
                theme::strong(ui, &format!("{} {unit}", g.length), 15.0, colour::ink());
            });
        }
        if g.mode == 0 {
            let labels = [
                "Lowercase",
                "Uppercase",
                "Digits",
                "Symbols",
                "Leave out look-alikes such as l, 1, O and 0",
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
                theme::text(
                    ui,
                    "Check length and character choices.",
                    16.0,
                    colour::red(),
                );
            } else {
                ui.add(
                    egui::Label::new(
                        RichText::new(g.output.as_str())
                            .font(theme::mono(20.0))
                            .color(colour::ink()),
                    )
                    .wrap(),
                );
                if g.mode != 2 {
                    theme::strength(ui, &g.output);
                }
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
            let n = g.length;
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
        let flags = tools::review(&v.notes);
        let total = v
            .notes
            .iter()
            .filter(|n| n.kind == "login" && n.trashed_at == 0 && !n.field("password").is_empty())
            .count();
        egui::ScrollArea::vertical()
            .auto_shrink([false, false])
            .show(ui, |ui| {
                ui.set_max_width(760.0);
                theme::inset(ui, |ui| {
                    let headline = if total == 0 {
                        "No passwords yet".to_string()
                    } else if flags.is_empty() {
                        format!("All {total} look good")
                    } else {
                        format!("{} of {total} need a look", flags.len())
                    };
                    theme::heading(ui, &headline, 24.0);
                    theme::muted(ui, "Checks for reused, old or easily guessed passwords, on this computer only. It cannot tell whether a password has leaked.");
                });
                let mut shown = std::collections::HashSet::new();
                for (problem, title, advice) in [
                    ("Reused", "REUSED", "If one site leaks it, the others are open too. Change these first."),
                    ("Short or common pattern", "EASY TO GUESS", "Replace with a generated password."),
                    ("Over 90 days old", "OVER 90 DAYS OLD", "Fine if strong and unique. Change any you have shared."),
                ] {
                    let group: Vec<_> = flags
                        .iter()
                        .filter(|(id, f)| f.contains(&problem) && shown.insert(id.clone()))
                        .filter_map(|(id, _)| v.find(id).cloned())
                        .collect();
                    if group.is_empty() {
                        continue;
                    }
                    theme::section_label(ui, &format!("{title} · {}", group.len()));
                    theme::muted(ui, advice);
                    ui.add_space(4.0);
                    for n in group {
                        let r = theme::row(ui, ("health", &n.id), false, |ui| {
                            ui.horizontal(|ui| {
                                theme::avatar(ui, "login", n.display_title(), 36.0);
                                ui.vertical(|ui| {
                                    ui.spacing_mut().item_spacing.y = 1.0;
                                    theme::strong(ui, n.display_title(), 15.0, colour::ink());
                                    theme::muted(ui, n.field("username"));
                                });
                            });
                        });
                        if r.clicked() {
                            self.open_item(&n.id);
                        }
                    }
                }
            });
    }

    pub fn due_page(&mut self, ui: &mut Ui, v: &mut Unlocked) {
        self.sub_header(ui, "Document due dates", "Tools");
        theme::text(
            ui,
            "Dates remain encrypted. This is an in-app review with no background notifications. Use YYYY-MM-DD in document expiry.",
            14.0,
            colour::muted(),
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
                    theme::text(
                        ui,
                        "No documents have an expiry date.",
                        16.0,
                        colour::muted(),
                    );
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
