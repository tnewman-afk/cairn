//! Login codes: the live list, adding by QR code or key, and links between a code and the record
//! it belongs to. A code can live on its own, so nothing else has to be filled in.

use crate::app::{App, Deferred, Modal, Nav, Page, Pane, Work};
use crate::items::unix_seconds;
use crate::theme::{self, colour};
use crate::vault::Unlocked;
use cairn_core::note::{Note, now_ms};
use cairn_core::otpauth::Account;
use cairn_core::totp::Totp;
use eframe::egui::{self, Align, Layout, RichText, Ui, Vec2};
use std::collections::HashSet;

/// The record a stand-alone code belongs to. Kept out of forms and lists of fields.
pub const LINK: &str = "linked_item";

/// Fields the app manages itself.
pub fn internal(key: &str) -> bool {
    key.starts_with("android_") || key == LINK
}

/// Stand-alone codes linked to a record.
pub fn linked_to<'a>(notes: &'a [Note], id: &str) -> Vec<&'a Note> {
    let mut out: Vec<&Note> = notes
        .iter()
        .filter(|n| n.kind == "authenticator" && n.trashed_at == 0 && n.field(LINK) == id)
        .collect();
    out.sort_by_key(|n| n.display_title().to_lowercase());
    out
}

/// The record a stand-alone code is linked to, unless it was deleted.
pub fn record<'a>(notes: &'a [Note], code: &Note) -> Option<&'a Note> {
    let id = code.field(LINK);
    notes
        .iter()
        .find(|n| !id.is_empty() && n.id == id && n.trashed_at == 0)
}

/// Every record that has a login code, its own or a linked one.
pub fn with_codes(notes: &[Note]) -> HashSet<String> {
    notes
        .iter()
        .filter(|n| n.trashed_at == 0 && !n.field("totp").is_empty())
        .map(|n| {
            if n.kind == "authenticator" {
                n.field(LINK).to_string()
            } else {
                n.id.clone()
            }
        })
        .collect()
}

fn plain(s: &str) -> String {
    s.to_lowercase()
        .chars()
        .filter(|c| c.is_alphanumeric())
        .collect()
}

/// A login for the same service without a code, preferring the same account name.
pub fn suggestion<'a>(notes: &'a [Note], code: &Note) -> Option<&'a Note> {
    let service = plain(&code.title);
    let account = code.field("username").trim().to_lowercase();
    if service.chars().count() < 3 {
        return None;
    }
    let taken = with_codes(notes);
    let matches: Vec<&Note> = notes
        .iter()
        .filter(|n| n.kind == "login" && n.trashed_at == 0 && !taken.contains(&n.id))
        .filter(|n| {
            plain(&n.title).contains(&service) || plain(n.field("url")).contains(&service)
        })
        .collect();
    matches
        .iter()
        .find(|n| !account.is_empty() && n.field("username").trim().to_lowercase() == account)
        .or(matches
            .first()
            .filter(|_| matches.len() == 1 || !account.is_empty()))
        .copied()
}

fn key_of(stored: &str) -> String {
    Account::parse(stored)
        .map(|a| a.secret.to_string())
        .unwrap_or_default()
}

/// The code and time left, drawn the same way in lists and on an item's page.
pub fn live(ui: &mut Ui, value: &str, size: f32) {
    let now = unix_seconds();
    match Totp::parse(value) {
        Ok(t) => {
            let left = t.remaining(now);
            let tint = if left <= 5 {
                colour::red()
            } else {
                colour::green()
            };
            ui.horizontal(|ui| {
                ui.label(
                    RichText::new(t.grouped(now))
                        .font(theme::mono(size))
                        .color(tint),
                );
                theme::ring(ui, left, t.period(), size * 1.1);
                if left <= 7 {
                    theme::muted(ui, &format!("Next {}", t.grouped(now + left)));
                }
            });
        }
        Err(_) => {
            theme::text(ui, "Check setup key", 16.0, colour::red());
        }
    }
}

impl App {
    pub fn copy_code(&mut self, value: &str) {
        match Totp::parse(value) {
            Ok(t) => self.copy_secret(&t.code(unix_seconds())),
            Err(e) => self.toast(&e),
        }
    }

    /// One code in the Codes list. A click copies it, as in every authenticator.
    pub fn code_row(&mut self, ui: &mut Ui, v: &Unlocked, n: &Note, selected: bool) {
        let account = n.field("username");
        let place = if n.kind == "authenticator" {
            record(&v.notes, n).map(|r| format!("Linked to {}", r.display_title()))
        } else {
            Some("In your login".into())
        };
        let detail: Vec<&str> = [account, place.as_deref().unwrap_or("")]
            .into_iter()
            .filter(|s| !s.is_empty())
            .collect();
        let mut open = false;
        let r = theme::row(ui, ("code", &n.id), selected, |ui| {
            ui.horizontal(|ui| {
                theme::avatar(ui, &n.kind, n.display_title(), 40.0);
                ui.vertical(|ui| {
                    ui.set_width((ui.available_width() - 74.0).max(150.0));
                    ui.spacing_mut().item_spacing.y = 1.0;
                    ui.add(
                        egui::Label::new(
                            RichText::new(n.display_title())
                                .font(theme::bold(15.0))
                                .color(colour::ink()),
                        )
                        .truncate(),
                    );
                    if !detail.is_empty() {
                        ui.add(
                            egui::Label::new(
                                RichText::new(detail.join(" · "))
                                    .font(theme::sans(12.5))
                                    .color(colour::muted()),
                            )
                            .truncate(),
                        );
                    }
                    live(ui, n.field("totp"), 25.0);
                });
                ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                    open = theme::quiet(ui, "Open", colour::green()).clicked();
                });
            });
        });
        r.widget_info(|| {
            egui::WidgetInfo::labeled(
                egui::Role::Button,
                true,
                format!("Copy code for {}, {account}", n.display_title()),
            )
        });
        self.record_menu(&r, n, false);
        if open {
            self.deferred
                .push(Deferred::Nav(Nav::Pane(Pane::Detail(n.id.clone()))));
        } else if r.on_hover_text("Click to copy").clicked() {
            self.copy_code(n.field("totp"));
        }
    }

    /// The codes on an item's own page.
    pub fn code_cards(&mut self, ui: &mut Ui, v: &Unlocked, n: &Note) {
        let mut shown = false;
        if !n.field("totp").is_empty() {
            self.code_card(ui, n, "Login code", false);
            shown = true;
        }
        for code in linked_to(&v.notes, &n.id) {
            let title = format!("Login code · {}", code.display_title());
            self.code_card(ui, code, &title, true);
            shown = true;
        }
        if n.kind == "login" && !shown {
            if theme::small(ui, "Add login code").clicked() {
                self.modal = Some(Modal::AddCode {
                    record: Some(n.id.clone()),
                });
            }
            ui.add_space(8.0);
        }
        if n.kind == "authenticator" {
            let linked = record(&v.notes, n).map(|r| (r.id.clone(), r.display_title().to_string()));
            ui.horizontal_wrapped(|ui| match &linked {
                Some((id, title)) => {
                    theme::text(ui, &format!("Linked to {title}"), 14.0, colour::ink());
                    if theme::small(ui, "Open").clicked() {
                        self.deferred
                            .push(Deferred::Nav(Nav::Pane(Pane::Detail(id.clone()))));
                    }
                    if theme::small(ui, "Change").clicked() {
                        self.choose_record(n);
                    }
                    if theme::small(ui, "Remove link").clicked() {
                        self.deferred.push(Deferred::Link(n.id.clone(), None));
                    }
                }
                None => {
                    if theme::small(ui, "Link to a record").clicked() {
                        self.choose_record(n);
                    }
                    theme::muted(ui, "Shows this code beside a password");
                }
            });
            ui.add_space(8.0);
        }
    }

    fn code_card(&mut self, ui: &mut Ui, n: &Note, title: &str, other: bool) {
        theme::inset(ui, |ui| {
            theme::muted(ui, title);
            ui.horizontal(|ui| {
                ui.allocate_ui(
                    Vec2::new((ui.available_width() - 190.0).max(180.0), 0.0),
                    |ui| live(ui, n.field("totp"), 29.0),
                );
                ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                    if theme::small(ui, "Copy code").clicked() {
                        self.copy_code(n.field("totp"));
                    }
                    if other && theme::small(ui, "Open").clicked() {
                        self.deferred
                            .push(Deferred::Nav(Nav::Pane(Pane::Detail(n.id.clone()))));
                    }
                });
            });
        });
    }

    fn choose_record(&mut self, code: &Note) {
        self.modal = Some(Modal::LinkCode {
            code: code.id.clone(),
            query: String::new(),
        });
    }

    /// Reads a QR code away from the interface thread. `record` is the login it is for.
    pub fn read_qr(
        &mut self,
        record: Option<String>,
        read: impl FnOnce() -> Result<crate::qr::Found, String> + Send + 'static,
    ) {
        let epoch = self.work_epoch;
        self.toast("Reading the code…");
        self.spawn(move || Work::Qr(read(), record, epoch));
    }

    /// Stores scanned accounts, then shows where they went.
    pub fn received_codes(
        &mut self,
        found: Result<crate::qr::Found, String>,
        for_record: Option<String>,
    ) {
        self.toast = None;
        let (accounts, unsupported) = match found {
            Ok(f) => f,
            Err(e) => return self.notice("Could not add a code", &e),
        };
        if accounts.is_empty() {
            return self.notice(
                "Nothing to add",
                "Those are counter-based codes, which Cairn does not support.",
            );
        }
        // An open editor takes the key itself and saves it with the rest of the item.
        if let Some(d) = self
            .draft
            .as_mut()
            .filter(|d| Some(&d.id) == for_record.as_ref() && accounts.len() == 1)
        {
            let a = &accounts[0];
            d.note.set_field("totp", a.stored());
            if d.note.kind == "authenticator" {
                if d.note.title.trim().is_empty() {
                    d.note.title = a.display_name().to_string();
                }
                if d.note.field("username").is_empty() && !a.issuer.is_empty() {
                    d.note.set_field("username", a.name.clone());
                }
            }
            d.dirty_at = Some(std::time::Instant::now());
            return self.toast("Setup key filled in");
        }
        let shared = self.shared.clone();
        let mut g = shared.lock().unwrap();
        let Some(v) = g.as_mut() else { return };
        if let Some(id) = &for_record
            && accounts.len() == 1
            && let Some(mut login) = v
                .find(id)
                .filter(|n| n.kind == "login" && n.field("totp").is_empty())
                .cloned()
        {
            login.set_field("totp", accounts[0].stored());
            login.modified = now_ms();
            if self.store(v, login) {
                self.toast("Login code added");
            }
            return;
        }
        let mut known: HashSet<String> = v
            .notes
            .iter()
            .filter(|n| n.trashed_at == 0 && !n.field("totp").is_empty())
            .map(|n| key_of(n.field("totp")))
            .collect();
        let mut fresh: Vec<Note> = Vec::new();
        for a in &accounts {
            if !known.insert(a.secret.to_string()) {
                continue;
            }
            let mut n = Note::new("authenticator");
            n.title = a.display_name().to_string();
            if !a.issuer.is_empty() && !a.name.is_empty() {
                n.set_field("username", a.name.clone());
            }
            n.set_field("totp", a.stored());
            if let Some(id) = &for_record {
                n.set_field(LINK, id.clone());
            }
            fresh.push(n);
        }
        let repeated = accounts.len() - fresh.len();
        if fresh.is_empty() {
            let message = if accounts.len() == 1 {
                format!("You already have the code for {}.", accounts[0].display_name())
            } else {
                format!("All {} codes are already here.", accounts.len())
            };
            return self.notice("Already in Cairn", &message);
        }
        if v.notes.len() + fresh.len() > cairn_core::codec::MAX_NOTES {
            return self.notice(
                "Vault is full",
                "Delete some items before adding more codes.",
            );
        }
        if accounts.len() > 1 {
            self.modal = Some(Modal::ImportCodes {
                items: fresh,
                repeated,
                unsupported,
            });
            return;
        }
        let code = fresh.remove(0);
        let (id, title) = (code.id.clone(), code.title.clone());
        let offer = for_record
            .is_none()
            .then(|| suggestion(&v.notes, &code).map(|n| (n.id.clone(), n.display_title().into())))
            .flatten();
        if !self.store(v, code) {
            return;
        }
        self.toast(&format!("{title} added"));
        if for_record.is_none() {
            self.deferred.push(Deferred::Nav(Nav::Go(Page::Codes)));
        }
        if let Some((record, name)) = offer {
            self.modal = Some(Modal::OfferLink {
                code: id,
                record,
                name,
            });
        }
    }

    pub fn link(&mut self, code: &str, record: Option<String>) {
        let shared = self.shared.clone();
        let mut g = shared.lock().unwrap();
        let Some(v) = g.as_mut() else { return };
        let Some(mut c) = v.find(code).cloned() else {
            return;
        };
        match &record {
            Some(id) => c.set_field(LINK, id.clone()),
            None => c.remove_field(LINK),
        }
        c.modified = now_ms();
        if self.store(v, c) {
            self.toast(if record.is_some() {
                "Code linked"
            } else {
                "Link removed. The code is still in Codes."
            });
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn item(kind: &str, title: &str, fields: &[(&str, &str)]) -> Note {
        let mut n = Note::new(kind);
        n.title = title.into();
        for (k, v) in fields {
            n.set_field(k, (*v).into());
        }
        n
    }

    #[test]
    fn links_and_suggestions() {
        let a = item("login", "Forge", &[("username", "me@example.com")]);
        let b = item("login", "Forge (work)", &[("username", "Work@example.com")]);
        let mut code = item(
            "authenticator",
            "Forge",
            &[("username", "work@example.com"), ("totp", "JBSWY3DPEHPK3PXP")],
        );
        let mut all = vec![a.clone(), b.clone(), code.clone()];
        assert_eq!(suggestion(&all, &code).unwrap().id, b.id);
        code.set_field(LINK, b.id.clone());
        all[2] = code.clone();
        assert_eq!(linked_to(&all, &b.id).len(), 1);
        assert_eq!(record(&all, &code).unwrap().id, b.id);
        assert!(with_codes(&all).contains(&b.id) && !with_codes(&all).contains(&a.id));
        // Deleting the record leaves the code usable and unlinked.
        all[1].trashed_at = 1;
        assert!(record(&all, &code).is_none());
    }
}
