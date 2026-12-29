//! Vault, Codes and Folders: item lists with a details or editor pane beside them on wide windows.

use crate::app::{
    Action, AfterVerify, App, Deferred, FolderTarget, Modal, Nav, Page, Pane, PasswordPrompt,
    Purpose,
};
use crate::codes::{self, internal};
use crate::theme::{self, colour};
use crate::vault::Unlocked;
use cairn_core::note::{self, Note, field_label, type_name};
use cairn_core::tools;
use cairn_core::totp::Totp;
use eframe::egui::{self, Align, Layout, RichText, Ui, Vec2};
use std::time::Instant;
use zeroize::Zeroizing;

pub const SECTIONS: [&str; 10] = [
    "all",
    "favourites",
    "login",
    "authenticator",
    "card",
    "identity",
    "document",
    "note",
    "custom",
    "trash",
];
pub const TYPES: [&str; 7] = [
    "login",
    "authenticator",
    "card",
    "identity",
    "note",
    "document",
    "custom",
];

pub fn section_title(s: &str) -> &'static str {
    match s {
        "login" => "Passwords",
        "card" => "Cards",
        "identity" => "Identities",
        "note" => "Secure notes",
        "document" => "Documents",
        "custom" => "Custom",
        "authenticator" => "Login codes",
        "favourites" => "Favourites",
        "trash" => "Trash",
        _ => "All items",
    }
}

pub fn in_section(n: &Note, section: &str) -> bool {
    if n.kind == "folder" {
        return false;
    }
    if section == "trash" {
        return n.trashed_at != 0;
    }
    if n.trashed_at != 0 {
        return false;
    }
    match section {
        "favourites" => n.pinned,
        "authenticator" => {
            n.kind == "authenticator" || n.kind == "login" && !n.field("totp").is_empty()
        }
        "all" | "folder" => true,
        s => n.kind == s,
    }
}

pub fn folder_label(name: &str) -> &str {
    if name.is_empty() { "Unfiled" } else { name }
}

/// Folder names from folder records and item references, sorted case-insensitively.
pub fn folders(notes: &[Note]) -> Vec<String> {
    let mut f: Vec<String> = Vec::new();
    for n in notes {
        for name in [
            if n.kind == "folder" {
                n.title.as_str()
            } else {
                ""
            },
            n.folder.as_str(),
        ] {
            if !name.is_empty() && !f.iter().any(|x| x == name) {
                f.push(name.to_string());
            }
        }
    }
    f.sort_by_key(|a| a.to_lowercase());
    f
}

pub fn matches(text: &str, terms: &[&str]) -> bool {
    if terms.is_empty() {
        return true;
    }
    let lower = text.to_lowercase();
    terms.iter().all(|term| lower.contains(term))
}

/// What search looks at. Passwords, codes, card numbers and note contents are never included.
fn matches_item(n: &Note, terms: &[&str]) -> bool {
    if terms.is_empty() {
        return true;
    }
    let mut text = [n.title.as_str(), &n.folder, &n.tags, type_name(&n.kind)].join(" ");
    for key in [
        "username",
        "email",
        "url",
        "full_name",
        "cardholdername",
        "issuer",
        "documenttype",
    ] {
        text.push(' ');
        text += n.field(key);
    }
    for a in &n.attachments {
        text.push(' ');
        text += &a.name;
    }
    matches(&text, terms)
}

fn website(url: &str) -> &str {
    let s = url.trim();
    let s = s.split_once("://").map(|(_, r)| r).unwrap_or(s);
    s.strip_prefix("www.")
        .unwrap_or(s)
        .split('/')
        .next()
        .unwrap_or("")
}

/// A safe web address for a saved site, or `None`. Only ordinary web links are ever opened.
pub fn web(url: &str) -> Option<String> {
    let s = url.trim();
    if s.is_empty()
        || s.chars()
            .any(|c| c.is_whitespace() || c.is_control() || c == '"')
    {
        return None;
    }
    let full = if s.contains("://") {
        s.to_string()
    } else {
        format!("https://{s}")
    };
    let lower = full.to_lowercase();
    let host = website(&full);
    ((lower.starts_with("https://") || lower.starts_with("http://"))
        && host.contains('.')
        && !host.starts_with('.'))
    .then_some(full)
}

/// Card numbers in groups of four, as printed.
fn grouped(number: &str) -> String {
    let digits: String = number
        .chars()
        .filter(|c| !c.is_whitespace() && *c != '-')
        .collect();
    if !(12..=19).contains(&digits.len()) || !digits.bytes().all(|b| b.is_ascii_digit()) {
        return number.to_string();
    }
    digits
        .as_bytes()
        .chunks(4)
        .map(|c| std::str::from_utf8(c).unwrap_or(""))
        .collect::<Vec<_>>()
        .join(" ")
}

/// The line under an item's name: what tells it apart from similar ones.
fn summary(n: &Note, section: &str) -> String {
    let mut parts: Vec<String> = Vec::new();
    if n.kind != section {
        parts.push(type_name(&n.kind).to_string());
    }
    let detail = match n.kind.as_str() {
        "login" | "authenticator" if n.field("username").is_empty() => {
            website(n.field("url")).to_string()
        }
        "login" | "authenticator" => n.field("username").to_string(),
        "card" => {
            let digits: String = n
                .field("cardnumber")
                .chars()
                .filter(char::is_ascii_digit)
                .collect();
            if digits.len() >= 4 {
                format!("•••• {}", &digits[digits.len() - 4..])
            } else {
                String::new()
            }
        }
        "identity" if n.field("email").is_empty() => n.field("phone_number").to_string(),
        "identity" => n.field("email").to_string(),
        "document" if n.field("documentexpiry").is_empty() => n.field("documenttype").to_string(),
        "document" => format!("Expires {}", n.field("documentexpiry")),
        _ => String::new(),
    };
    if !detail.is_empty() && detail != n.title {
        parts.push(detail);
    }
    if section != "folder" && !n.folder.is_empty() {
        parts.push(n.folder.clone());
    }
    if parts.is_empty() {
        parts.push(type_name(&n.kind).to_string());
    }
    parts.join(" · ")
}

#[path = "record_menu.rs"]
mod record_menu;
pub use record_menu::RowAction;

enum ListKind<'a> {
    Section(&'a str),
    Codes,
    Folder(&'a str),
}

impl App {
    fn wide(ui: &Ui) -> bool {
        ui.available_width() >= 760.0
    }

    /// Lays out a list and the current pane side by side, or one at a time on narrow windows.
    fn split(
        &mut self,
        ui: &mut Ui,
        v: &mut Unlocked,
        list: impl FnOnce(&mut App, &mut Ui, &mut Unlocked),
    ) {
        let h = ui.available_height();
        if Self::wide(ui) {
            let list_w = (ui.available_width() * 0.4).clamp(330.0, 430.0);
            ui.horizontal_top(|ui| {
                ui.allocate_ui_with_layout(
                    Vec2::new(list_w, h),
                    Layout::top_down(Align::Min),
                    |ui| {
                        ui.set_min_height(h);
                        list(self, ui, v)
                    },
                );
                ui.add_space(18.0);
                ui.allocate_ui_with_layout(
                    Vec2::new(ui.available_width(), h),
                    Layout::top_down(Align::Min),
                    |ui| {
                        ui.set_min_height(h);
                        self.pane_ui(ui, v)
                    },
                );
            });
        } else if self.pane == Pane::Empty {
            list(self, ui, v);
        } else {
            self.pane_ui(ui, v);
        }
    }

    pub fn search(&mut self, ui: &mut Ui, hint: &str) {
        ui.horizontal(|ui| {
            let width = ui.available_width() - if self.query.is_empty() { 0.0 } else { 78.0 };
            let field = ui
                .allocate_ui(Vec2::new(width, 42.0), |ui| {
                    theme::input(ui, &mut self.query, hint, false, 240)
                })
                .inner;
            let clear = !self.query.is_empty() && theme::small(ui, "Clear").clicked();
            if clear {
                self.query.clear();
            }
            if std::mem::take(&mut self.focus_search) || clear {
                field.request_focus();
            }
        });
    }

    pub fn toggle_sections(&mut self, docked: bool) {
        let state = if docked {
            &mut self.sections_open
        } else {
            &mut self.compact_drawer
        };
        *state = !*state;
        self.focus_sections = *state;
        self.focus_toggle = !*state;
    }

    fn sections(&mut self, ui: &mut Ui, v: &Unlocked, section: &str, docked: bool) {
        ui.horizontal(|ui| {
            theme::heading(ui, if docked { "Sections" } else { "Vault sections" }, 21.0);
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                if !docked && theme::small(ui, "Close").clicked() {
                    self.toggle_sections(docked);
                }
            });
        });
        ui.add_space(6.0);
        egui::ScrollArea::vertical()
            .id_salt("sections-scroll")
            .show(ui, |ui| {
                for id in SECTIONS {
                    if matches!(id, "login" | "trash") {
                        theme::line(ui);
                    }
                    let selected = id == section;
                    let count = v.notes.iter().filter(|n| in_section(n, id)).count();
                    let title = section_title(id);
                    let label = format!("{title}, {}", plural(count, "item"));
                    let (rect, r) = ui.allocate_exact_size(
                        Vec2::new(ui.available_width(), if docked { 44.0 } else { 50.0 }),
                        egui::Sense::click(),
                    );
                    let r = r.on_hover_cursor(egui::CursorIcon::PointingHand);
                    if selected || r.hovered() {
                        ui.painter().rect_filled(
                            rect,
                            10,
                            if selected {
                                colour::selected()
                            } else {
                                colour::paper()
                            },
                        );
                    }
                    theme::section_icon(
                        ui.painter(),
                        rect.left_center() + Vec2::new(20.0, 0.0),
                        id,
                    );
                    ui.painter().text(
                        rect.left_center() + Vec2::new(40.0, 0.0),
                        egui::Align2::LEFT_CENTER,
                        title,
                        if selected {
                            theme::bold(15.0)
                        } else {
                            theme::sans(15.0)
                        },
                        if selected {
                            colour::green()
                        } else {
                            colour::ink()
                        },
                    );
                    ui.painter().text(
                        rect.right_center() - Vec2::new(10.0, 0.0),
                        egui::Align2::RIGHT_CENTER,
                        count.to_string(),
                        theme::sans(13.0),
                        colour::muted(),
                    );
                    r.widget_info(|| {
                        egui::WidgetInfo::selected(egui::Role::Button, true, selected, &label)
                    });
                    if selected && std::mem::take(&mut self.focus_sections) {
                        r.request_focus();
                    }
                    if r.has_focus() || r.hovered() {
                        ui.painter().rect_stroke(
                            r.rect,
                            10,
                            egui::Stroke::new(1.5, colour::green()),
                            egui::StrokeKind::Inside,
                        );
                    }
                    if r.clicked() {
                        if !docked {
                            self.toggle_sections(false);
                        }
                        if !selected {
                            // Codes have a page of their own, with live values.
                            let page = if id == "authenticator" {
                                Page::Codes
                            } else {
                                Page::Vault(id.to_string())
                            };
                            self.deferred.push(Deferred::Nav(Nav::Go(page)));
                        }
                    }
                }
            });
    }

    pub fn vault_page(&mut self, ui: &mut Ui, v: &mut Unlocked, section: &str) {
        let docked = ui.ctx().content_rect().width() >= 1100.0;
        if docked {
            self.compact_drawer = false;
        }
        self.header(ui, section_title(section), "");
        if docked && self.sections_open {
            egui::Panel::left("vault-sections")
                .exact_size(224.0)
                .resizable(false)
                .show_separator_line(false)
                .frame(
                    egui::Frame::new()
                        .fill(colour::surface())
                        .corner_radius(16)
                        .stroke(egui::Stroke::new(1.0, colour::line()))
                        .inner_margin(12)
                        .outer_margin(egui::Margin {
                            right: 16,
                            ..Default::default()
                        }),
                )
                .show(ui, |ui| self.sections(ui, v, section, true));
        }
        if self.compact_drawer && self.modal.is_none() {
            let id = egui::Id::unique("vault-drawer");
            let ctx = ui.ctx().clone();
            let modal = egui::Modal::new(id)
                .area(
                    egui::Modal::default_area(id)
                        .fade_in(false)
                        .anchor(egui::Align2::LEFT_TOP, Vec2::ZERO),
                )
                .frame(theme::panel_frame())
                .show(&ctx, |ui| {
                    let size = ctx.content_rect().size();
                    let width = if size.x < 720.0 { size.x - 46.0 } else { 304.0 };
                    ui.set_width(width);
                    ui.set_height((size.y - 46.0).max(150.0));
                    self.sections(ui, v, section, false);
                });
            if modal.should_close() && self.compact_drawer {
                self.toggle_sections(false);
            }
        }
        self.split(ui, v, |app, ui, v| {
            app.item_list(ui, v, ListKind::Section(section))
        });
    }

    pub fn codes_page(&mut self, ui: &mut Ui, v: &mut Unlocked) {
        self.header(ui, "Codes", "");
        self.split(ui, v, |app, ui, v| app.item_list(ui, v, ListKind::Codes));
    }

    pub fn folder_page(&mut self, ui: &mut Ui, v: &mut Unlocked, name: &str) {
        if !name.is_empty() && !folders(&v.notes).iter().any(|f| f == name) {
            self.deferred.push(Deferred::Nav(Nav::Go(Page::Folders)));
            return;
        }
        self.sub_header(ui, folder_label(name), "Folders");
        let count = v
            .notes
            .iter()
            .filter(|n| n.kind != "folder" && n.trashed_at == 0 && n.folder == name)
            .count();
        ui.horizontal(|ui| {
            theme::muted(ui, &plural(count, "item"));
            if !name.is_empty() {
                ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                    if theme::small(ui, "Delete folder").clicked() {
                        self.modal = Some(Modal::Confirm {
                            title: "Delete folder?".into(),
                            message: "Items in this folder will move to Unfiled. Your saved items will not be deleted.".into(),
                            confirm: "Delete folder".into(),
                            action: Action::DeleteFolder(name.to_string()),
                        });
                    }
                    if theme::small(ui, "Rename").clicked() {
                        self.modal = Some(Modal::Text {
                            title: "Rename folder".into(),
                            hint: "Folder name".into(),
                            value: name.to_string(),
                            error: String::new(),
                            action: crate::app::TextAction::RenameFolder(name.to_string()),
                        });
                    }
                    if theme::small(ui, "Add existing items").clicked() {
                        let mut items: Vec<(String, String, bool)> = v
                            .notes
                            .iter()
                            .filter(|n| n.kind != "folder" && n.trashed_at == 0)
                            .map(|n| {
                                let other = if n.folder.is_empty() || n.folder == name { String::new() } else { format!(" · {}", n.folder) };
                                (n.id.clone(), format!("{} · {}{}", n.display_title(), type_name(&n.kind), other), n.folder == name)
                            })
                            .collect();
                        items.sort_by_key(|(_, l, _)| l.to_lowercase());
                        if items.is_empty() {
                            self.notice("No saved items", "Create an item to add to this folder.");
                        } else {
                            self.modal = Some(Modal::FolderItems { name: name.to_string(), items });
                        }
                    }
                });
            }
        });
        ui.add_space(6.0);
        let name = name.to_string();
        self.split(ui, v, |app, ui, v| {
            app.item_list(ui, v, ListKind::Folder(&name))
        });
    }

    pub fn folders_page(&mut self, ui: &mut Ui, v: &mut Unlocked) {
        self.header(ui, "Folders", "Keep related items together");
        theme::input(ui, &mut self.folder_query, "Search folders", false, 240);
        ui.add_space(8.0);
        let q = self.folder_query.to_lowercase();
        let mut names = vec![String::new()];
        names.extend(folders(&v.notes));
        let list_h = ui.available_height() - 60.0;
        egui::ScrollArea::vertical()
            .max_height(list_h)
            .auto_shrink([false, false])
            .show(ui, |ui| {
                let mut matches = 0;
                for name in names {
                    if !folder_label(&name).to_lowercase().contains(&q) {
                        continue;
                    }
                    matches += 1;
                    let count = v
                        .notes
                        .iter()
                        .filter(|n| n.kind != "folder" && n.trashed_at == 0 && n.folder == name)
                        .count();
                    if theme::action_row(ui, folder_label(&name), &plural(count, "item")).clicked()
                    {
                        self.deferred
                            .push(Deferred::Nav(Nav::Go(Page::Folder(name.clone()))));
                    }
                }
                if matches == 0 {
                    theme::text(ui, "No matching folders", 16.0, colour::muted());
                }
            });
        ui.add_space(8.0);
        if theme::full(ui, "New folder", true).clicked() {
            self.new_folder(None, true);
        }
    }

    pub fn new_folder(&mut self, assign: Option<FolderTarget>, open: bool) {
        self.modal = Some(Modal::Text {
            title: "New folder".into(),
            hint: "Folder name".into(),
            value: String::new(),
            error: String::new(),
            action: crate::app::TextAction::NewFolder { assign, open },
        });
    }

    fn item_list(&mut self, ui: &mut Ui, v: &mut Unlocked, kind: ListKind) {
        let (filter, folder) = match kind {
            ListKind::Section(s) => (s, None),
            ListKind::Codes => ("authenticator", None),
            ListKind::Folder(f) => ("folder", Some(f)),
        };
        let code_page = filter == "authenticator";
        let here = |n: &Note| in_section(n, filter) && folder.is_none_or(|f| n.folder == f);
        let hint = match folder {
            Some(f) => format!("Search in {}", folder_label(f)),
            None if code_page => "Search codes".to_owned(),
            None => format!("Search {}", section_title(filter).to_lowercase()),
        };
        self.search(ui, &hint);
        ui.add_space(4.0);
        let q = self.query.to_lowercase();
        let terms: Vec<_> = q.split_whitespace().collect();
        let count = v.notes.iter().filter(|n| here(n)).count();
        let mut items: Vec<&Note> = v
            .notes
            .iter()
            .filter(|n| here(n) && matches_item(n, &terms))
            .collect();
        let elsewhere = if terms.is_empty() || filter == "all" {
            0
        } else {
            v.notes
                .iter()
                .filter(|n| n.trashed_at == 0 && n.kind != "folder" && !here(n))
                .filter(|n| matches_item(n, &terms))
                .count()
        };
        let word = if code_page { "code" } else { "item" };
        ui.horizontal(|ui| {
            theme::muted(
                ui,
                &if terms.is_empty() {
                    plural(count, word)
                } else {
                    format!("{} of {}", items.len(), plural(count, word))
                },
            );
            if code_page && count > 0 {
                theme::muted(ui, "· click to copy");
            }
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                if filter == "trash" {
                    if count > 0 && theme::quiet(ui, "Empty Trash", colour::red()).clicked() {
                        self.modal = Some(Modal::Confirm {
                            title: "Empty Trash?".into(),
                            message: format!("{} will be deleted for good, here and on paired devices when they next sync. Older backups keep their copies.", plural(count, "item")),
                            confirm: "Delete all".into(),
                            action: Action::EmptyTrash,
                        });
                    }
                } else if !code_page {
                    let az = self.settings.alphabetical;
                    if theme::quiet(ui, if az { "A–Z" } else { "Recent" }, colour::green())
                        .on_hover_text(if az { "Sorted by name. Click to sort by recent edits" } else { "Sorted by recent edits. Click to sort by name" })
                        .clicked()
                    {
                        self.settings.alphabetical = !az;
                        self.settings.save(&self.paths);
                    }
                }
            });
        });
        let by_name = |a: &Note, b: &Note| {
            a.display_title()
                .to_lowercase()
                .cmp(&b.display_title().to_lowercase())
        };
        let alphabetical = code_page || self.settings.alphabetical;
        items.sort_by(|a, b| {
            if filter == "trash" {
                b.trashed_at.cmp(&a.trashed_at)
            } else if alphabetical {
                b.pinned.cmp(&a.pinned).then_with(|| by_name(a, b))
            } else {
                b.pinned.cmp(&a.pinned).then(b.modified.cmp(&a.modified))
            }
        });
        let selected = match &self.pane {
            Pane::Detail(id) | Pane::Edit(id) | Pane::History(id) => id.clone(),
            Pane::Empty => String::new(),
        };
        let button = filter != "trash";
        let list_h = ui.available_height() - if button { 58.0 } else { 0.0 };
        let with_codes = codes::with_codes(&v.notes);
        let mut open: Option<String> = None;
        egui::ScrollArea::vertical()
            .id_salt(("items", filter))
            .max_height(list_h)
            .auto_shrink([false, false])
            .show(ui, |ui| {
                ui.spacing_mut().item_spacing.y = 6.0;
                for n in &items {
                    if code_page {
                        self.code_row(ui, v, n, selected == n.id);
                        continue;
                    }
                    let has_code = n.kind != "authenticator" && with_codes.contains(&n.id);
                    let r = item_row(ui, n, filter, selected == n.id, has_code);
                    self.record_menu(&r, n, false);
                    if r.clicked() {
                        open = Some(n.id.clone());
                    }
                }
                if items.is_empty() {
                    ui.add_space(20.0);
                    theme::heading(
                        ui,
                        if !terms.is_empty() {
                            "No matching items"
                        } else if code_page {
                            "No login codes yet"
                        } else {
                            "No items here"
                        },
                        26.0,
                    );
                    theme::text(
                        ui,
                        if !terms.is_empty() {
                            "Try fewer words or clear your search."
                        } else {
                            match filter {
                                "trash" => "Deleted items will appear here for recovery.",
                                "favourites" => "Open an item and choose Add to favourites.",
                                "authenticator" => "Use Cairn as your authenticator. When a site offers an authenticator app, choose Add code and read its QR code from the screen. You do not need to save a password too.",
                                "folder" => "Add existing items or create an item here.",
                                _ => "Use Add to create the first item in this section.",
                            }
                        },
                        15.0,
                        colour::muted(),
                    );
                }
                if elsewhere > 0 {
                    ui.add_space(6.0);
                    let label = format!(
                        "{elsewhere} match{} in other sections",
                        if elsewhere == 1 { "" } else { "es" }
                    );
                    if theme::small(ui, &label).clicked() {
                        self.deferred.push(Deferred::SearchAll(self.query.clone()));
                    }
                }
            });
        if let Some(id) = open {
            self.deferred
                .push(Deferred::Nav(Nav::Pane(Pane::Detail(id))));
        }
        if button {
            ui.add_space(8.0);
            let typed = TYPES.contains(&filter) && !code_page;
            let label = if code_page {
                "Add code".to_string()
            } else if typed {
                format!("Add {}", type_name(filter).to_lowercase())
            } else if folder.is_some() {
                "New item".into()
            } else {
                "Add item".into()
            };
            let add =
                theme::full(ui, &label, true).clicked() | std::mem::take(&mut self.add_requested);
            if add {
                if code_page {
                    self.modal = Some(Modal::AddCode { record: None });
                } else if typed {
                    self.create_item(v, filter, folder.unwrap_or(""));
                } else {
                    self.modal = Some(Modal::ChooseType {
                        folder: folder.unwrap_or("").to_string(),
                    });
                }
            }
        }
    }

    pub fn create_item(&mut self, v: &mut Unlocked, kind: &str, folder: &str) {
        if v.notes.len() >= cairn_core::codec::MAX_NOTES {
            self.notice("Vault is full", "Delete an item before creating another.");
            return;
        }
        // Nothing is stored until the item has content, so backing out leaves no empty entry.
        let mut n = Note::new(kind);
        n.folder = folder.to_string();
        let id = n.id.clone();
        self.fresh = Some(n);
        self.deferred.push(Deferred::Nav(Nav::Pane(Pane::Edit(id))));
    }

    fn pane_ui(&mut self, ui: &mut Ui, v: &mut Unlocked) {
        match self.pane.clone() {
            Pane::Empty => {
                ui.add_space(60.0);
                ui.vertical_centered(|ui| {
                    theme::heading(ui, "Nothing selected", 26.0);
                    theme::text(
                        ui,
                        "Choose an item to see its details.",
                        15.0,
                        colour::muted(),
                    );
                });
            }
            Pane::Detail(id) => self.details(ui, v, &id),
            Pane::Edit(id) => {
                ui.push_id(("item-editor", &id), |ui| self.editor(ui, v, &id));
            }
            Pane::History(id) => self.history_pane(ui, v, &id),
        }
    }

    fn pane_frame(ui: &mut Ui, add: impl FnOnce(&mut Ui)) {
        theme::panel_frame().show(ui, |ui| {
            ui.set_width(ui.available_width());
            ui.set_min_height(ui.available_height() - 46.0);
            egui::ScrollArea::vertical()
                .id_salt("pane")
                .auto_shrink([false, false])
                .show(ui, |ui| {
                    ui.set_width(ui.available_width() - 8.0);
                    add(ui)
                });
        });
    }

    fn pane_top(&mut self, ui: &mut Ui, caption: &str) {
        ui.horizontal(|ui| {
            if theme::small(ui, "‹ Back").clicked() {
                self.deferred.push(Deferred::Nav(Nav::Back));
            }
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                theme::muted(ui, caption)
            });
        });
        ui.add_space(10.0);
    }

    fn details(&mut self, ui: &mut Ui, v: &mut Unlocked, id: &str) {
        let Some(n) = v.find(id).cloned() else {
            self.deferred.push(Deferred::Nav(Nav::Pane(Pane::Empty)));
            return;
        };
        Self::pane_frame(ui, |ui| {
            ui.horizontal(|ui| {
                if theme::small(ui, "‹ Back").clicked() {
                    self.deferred.push(Deferred::Nav(Nav::Back));
                }
                ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                    if n.trashed_at != 0 {
                        return;
                    }
                    if theme::small_primary(ui, "Edit").clicked() {
                        self.deferred
                            .push(Deferred::Nav(Nav::Pane(Pane::Edit(id.to_string()))));
                    }
                    if theme::small(
                        ui,
                        if n.pinned {
                            "Remove favourite"
                        } else {
                            "Add to favourites"
                        },
                    )
                    .clicked()
                    {
                        let mut c = n.clone();
                        c.pinned = !c.pinned;
                        self.store(v, c);
                    }
                });
            });
            ui.add_space(12.0);
            ui.horizontal(|ui| {
                theme::avatar(ui, &n.kind, n.display_title(), 46.0);
                ui.vertical(|ui| {
                    ui.spacing_mut().item_spacing.y = 1.0;
                    theme::heading(ui, n.display_title(), 27.0);
                    let folder = if n.folder.is_empty() {
                        String::new()
                    } else {
                        format!(" · {}", n.folder)
                    };
                    theme::muted(ui, &format!("{}{}", type_name(&n.kind), folder));
                });
            });
            ui.add_space(12.0);
            if n.trashed_at != 0 {
                theme::text(ui, "This item is in Trash.", 15.0, colour::red());
                ui.add_space(6.0);
                if theme::full(ui, "Restore item", true).clicked() {
                    let mut c = n.clone();
                    c.trashed_at = 0;
                    if self.store(v, c) {
                        self.toast("Item restored");
                    }
                }
                if theme::full(ui, "Delete permanently", false).clicked() {
                    self.modal = Some(Modal::Confirm {
                        title: "Delete permanently?".into(),
                        message: "Older backups still keep this item. Paired devices delete it when they next sync.".into(),
                        confirm: "Delete".into(),
                        action: Action::DeletePermanently(id.to_string()),
                    });
                }
                return;
            }
            for (k, val) in &n.fields {
                if internal(k) || k == "totp" || val.is_empty() {
                    continue;
                }
                let label = if n.kind == "authenticator" && k == "username" {
                    "Account".to_string()
                } else {
                    field_label(k)
                };
                self.field(ui, id, &label, k, val, tools::secret(k));
            }
            self.code_cards(ui, v, &n);
            if !n.body.is_empty() || n.kind == "note" {
                let mut value = if n.body.is_empty() {
                    n.title.as_str()
                } else {
                    n.body.as_str()
                };
                theme::inset(ui, |ui| {
                    theme::muted(ui, "Notes");
                    ui.add(
                        egui::TextEdit::multiline(&mut value)
                            .id(egui::Id::unique(("read-note", id)))
                            .font(theme::sans(16.0))
                            .desired_rows(1)
                            .desired_width(ui.available_width())
                            .frame(egui::Frame::NONE),
                    );
                    ui.horizontal_wrapped(|ui| {
                        if theme::small(ui, "Copy note").clicked() {
                            self.copy_secret(value);
                        }
                        if n.kind == "note" && theme::small(ui, "Open in Notes").clicked() {
                            self.deferred.push(Deferred::Nav(Nav::Go(Page::Notes)));
                            self.deferred
                                .push(Deferred::Nav(Nav::Note(Some(id.into()))));
                        }
                    });
                });
            }
            if !n.tags.trim().is_empty() {
                ui.add_space(4.0);
                theme::muted(ui, &format!("Tags: {}", n.tags));
            }
            self.files_section(ui, v, &n);
            theme::section_label(ui, "MANAGE");
            ui.horizontal_wrapped(|ui| {
                if theme::small(ui, &format!("Folder: {}", folder_label(&n.folder)))
                    .on_hover_text("Move to folder")
                    .clicked()
                {
                    self.modal = Some(Modal::ChooseFolder {
                        current: n.folder.clone(),
                        target: FolderTarget::Item(id.to_string()),
                    });
                }
                if n.kind == "login" && theme::small(ui, "Password history").clicked() {
                    self.deferred
                        .push(Deferred::Nav(Nav::Pane(Pane::History(id.to_string()))));
                }
                if !n.field("totp").is_empty()
                    && Totp::parse(n.field("totp")).is_ok()
                    && theme::small(ui, "Show setup QR code").clicked()
                {
                    self.verify("Show setup QR code", AfterVerify::SetupCode(id.to_string()));
                }
                if theme::small(ui, "Share an encrypted copy").clicked() {
                    self.modal = Some(Modal::Password(PasswordPrompt {
                        title: "Share an encrypted copy".into(),
                        purpose: Purpose::Transfer(id.to_string()),
                        first: Zeroizing::new(String::new()),
                        second: Zeroizing::new(String::new()),
                        error: String::new(),
                        working: false,
                    }));
                }
                if theme::destructive(ui, "Move to Trash").clicked() {
                    let mut c = n.clone();
                    c.trashed_at = note::now_ms();
                    if self.store(v, c) {
                        self.toast_undo(&format!("{} moved to Trash", n.display_title()), id);
                        self.deferred.push(Deferred::Nav(Nav::Pane(Pane::Empty)));
                    }
                }
            });
            if n.kind == "login" && !n.field("android_package").is_empty() {
                ui.add_space(6.0);
                theme::muted(
                    ui,
                    &format!("Linked Android app: {}", n.field("android_package")),
                );
            }
            ui.add_space(10.0);
            theme::text(
                ui,
                &format!("Last edited {}", crate::app::date(n.modified)),
                12.0,
                colour::muted(),
            );
        });
    }

    /// A read-only field with Show/Hide for secrets and Copy, matching the phone's details view.
    fn field(&mut self, ui: &mut Ui, id: &str, label: &str, key: &str, value: &str, secret: bool) {
        let reveal_key = format!("{id}/{key}");
        let shown = !secret || self.revealed.contains_key(&reveal_key);
        let text = if !shown {
            "••••••••••••".to_string()
        } else if key == "cardnumber" {
            grouped(value)
        } else {
            value.to_string()
        };
        let site = (key == "url").then(|| web(value)).flatten();
        theme::inset(ui, |ui| {
            ui.horizontal(|ui| {
                let buttons = 66.0
                    + if secret { 62.0 } else { 0.0 }
                    + if site.is_some() { 66.0 } else { 0.0 };
                ui.vertical(|ui| {
                    ui.set_width((ui.available_width() - buttons).max(120.0));
                    ui.spacing_mut().item_spacing.y = 1.0;
                    theme::muted(ui, label);
                    // Letters and digits that look alike are easier to tell apart in monospace.
                    let font = if secret && shown {
                        theme::mono(16.0)
                    } else {
                        theme::sans(16.0)
                    };
                    ui.add(
                        egui::Label::new(RichText::new(text).font(font).color(colour::ink()))
                            .wrap(),
                    );
                });
                ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                    ui.spacing_mut().button_padding.x = 9.0;
                    if theme::quiet(ui, "Copy", colour::green()).clicked() {
                        self.copy_secret(value);
                    }
                    if secret
                        && theme::quiet(ui, if shown { "Hide" } else { "Show" }, colour::green())
                            .clicked()
                    {
                        if shown {
                            self.revealed.remove(&reveal_key);
                        } else {
                            self.revealed.insert(reveal_key.clone(), Instant::now());
                        }
                    }
                    if let Some(site) = site
                        && theme::quiet(ui, "Open", colour::green())
                            .on_hover_text("Open in your browser")
                            .clicked()
                    {
                        ui.ctx().open_url(egui::OpenUrl::new_tab(site));
                    }
                });
            });
        });
    }

    pub fn copy_secret(&mut self, value: &str) {
        if value.is_empty() {
            self.toast("Write something to copy first.");
            return;
        }
        if self.clipboard.warned {
            if self.clipboard.copy(value) {
                self.toast("Copied. Clears in 30 seconds.");
            } else {
                self.toast("Clipboard unavailable. Try copying again.");
            }
        } else {
            self.modal = Some(Modal::Copy {
                value: Zeroizing::new(value.to_string()),
            });
        }
    }

    fn history_pane(&mut self, ui: &mut Ui, v: &mut Unlocked, id: &str) {
        let Some(n) = v.find(id).cloned() else { return };
        Self::pane_frame(ui, |ui| {
            self.pane_top(ui, n.display_title());
            theme::heading(ui, "Password history", 30.0);
            theme::text(
                ui,
                "Up to ten previous versions. Restoring here does not change the password on a website.",
                14.0,
                colour::muted(),
            );
            ui.add_space(12.0);
            for (i, r) in n.history.iter().enumerate() {
                self.field(
                    ui,
                    id,
                    &crate::app::date(r.when),
                    &format!("history{i}"),
                    &r.value,
                    true,
                );
                if theme::small(ui, "Restore this stored password").clicked() {
                    let mut c = n.clone();
                    c.change_password(&r.value);
                    if self.store(v, c) {
                        self.deferred
                            .push(Deferred::Nav(Nav::Pane(Pane::Detail(id.to_string()))));
                    }
                }
                ui.add_space(10.0);
            }
            if n.history.is_empty() {
                theme::text(ui, "No previous versions.", 16.0, colour::muted());
            }
        });
    }

    fn editor(&mut self, ui: &mut Ui, v: &mut Unlocked, id: &str) {
        if self.draft.as_ref().map(|d| d.id != id).unwrap_or(true) {
            return;
        }
        let mut copy_note = None;
        let mut save_explicit = false;
        let mut close = false;
        let mut custom = false;
        let mut generate = false;
        let mut choose_folder = false;
        let mut read_qr = false;
        Self::pane_frame(ui, |ui| {
            let d = self.draft.as_mut().unwrap();
            ui.horizontal(|ui| {
                if theme::small(ui, "‹ Back").clicked() {
                    close = true;
                }
                ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                    theme::muted(ui, "Password manager")
                });
            });
            ui.add_space(10.0);
            theme::heading(
                ui,
                &format!(
                    "{} {}",
                    if v.find(id).is_some() { "Edit" } else { "New" },
                    type_name(&d.note.kind).to_lowercase()
                ),
                28.0,
            );
            ui.add_space(6.0);
            let code_item = d.note.kind == "authenticator";
            let title = theme::input(
                ui,
                &mut d.note.title,
                if code_item { "Service" } else { "Title" },
                false,
                240,
            );
            if std::mem::take(&mut d.focus) {
                title.request_focus();
            }
            let mut changed = title.changed();
            ui.horizontal(|ui| {
                theme::text(
                    ui,
                    &d.status,
                    13.0,
                    if d.status.starts_with("Not saved") {
                        colour::red()
                    } else {
                        colour::muted()
                    },
                );
                ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                    if theme::small_primary(ui, "Save changes").clicked() {
                        save_explicit = true;
                    }
                });
            });
            let keys: Vec<String> = {
                let mut k: Vec<String> = note::template(&d.note.kind)
                    .iter()
                    .map(|s| s.to_string())
                    .collect();
                for (f, _) in &d.note.fields {
                    if !k.contains(f) {
                        k.push(f.clone());
                    }
                }
                k.retain(|k| !internal(k));
                k
            };
            if keys.iter().any(|k| k == "password") {
                theme::text(
                    ui,
                    "Passwords change only when you choose Save changes. Other edits save automatically. Unsaved passwords are discarded when Cairn locks.",
                    12.0,
                    colour::muted(),
                );
            }
            ui.add_space(8.0);
            for k in keys {
                let label = match (code_item, k.as_str()) {
                    (true, "username") => "Account (optional)".to_string(),
                    (true, "totp") => "Setup key".to_string(),
                    _ => field_label(&k),
                };
                theme::text(ui, &label, 13.0, colour::muted());
                if k == "password" {
                    ui.horizontal(|ui| {
                        let w = ui.available_width() - 210.0;
                        ui.allocate_ui(Vec2::new(w, 44.0), |ui| {
                            let r = theme::input(
                                ui,
                                &mut d.password,
                                "Password",
                                !d.show_password,
                                cairn_core::codec::MAX_FIELD,
                            );
                            if r.changed() {
                                d.status = "Password not saved · choose Save changes".into();
                            }
                        });
                        if theme::small(ui, if d.show_password { "Hide" } else { "Show" }).clicked()
                        {
                            d.show_password = !d.show_password;
                        }
                        if theme::small(ui, "Generate").clicked() {
                            generate = true;
                        }
                    });
                    theme::strength(ui, &d.password);
                } else if k == "totp" {
                    let mut value = d.note.field(&k).to_string();
                    ui.horizontal(|ui| {
                        let w = ui.available_width() - 130.0;
                        ui.allocate_ui(Vec2::new(w, 44.0), |ui| {
                            if theme::input(
                                ui,
                                &mut value,
                                "Paste the key the site shows",
                                true,
                                cairn_core::codec::MAX_FIELD,
                            )
                            .changed()
                            {
                                d.note.set_field(&k, value.clone());
                                changed = true;
                            }
                        });
                        if theme::small(ui, "Read QR code").clicked() {
                            read_qr = true;
                        }
                    });
                } else {
                    let mut value = d.note.field(&k).to_string();
                    let r = if k == "recoverycodes" {
                        theme::multiline(
                            ui,
                            &mut value,
                            &field_label(&k),
                            3,
                            cairn_core::codec::MAX_FIELD,
                        )
                    } else {
                        theme::input(
                            ui,
                            &mut value,
                            &field_label(&k),
                            tools::secret(&k),
                            cairn_core::codec::MAX_FIELD,
                        )
                    };
                    if r.changed() {
                        d.note.set_field(&k, value);
                        changed = true;
                    }
                }
                ui.add_space(6.0);
            }
            theme::text(ui, "Notes", 13.0, colour::muted());
            changed |= theme::multiline(
                ui,
                &mut d.note.body,
                "Notes",
                4,
                cairn_core::codec::MAX_BODY,
            )
            .changed();
            ui.add_space(6.0);
            if theme::small(ui, "Copy note").clicked() {
                copy_note = Some(if d.note.body.is_empty() && d.note.kind == "note" {
                    d.note.title.clone()
                } else {
                    d.note.body.clone()
                });
            }
            theme::text(ui, "Tags", 13.0, colour::muted());
            changed |= theme::input(ui, &mut d.note.tags, "Tags", false, 1024).changed();
            ui.add_space(6.0);
            theme::text(ui, "Folder", 13.0, colour::muted());
            if theme::small(ui, folder_label(&d.note.folder)).clicked() {
                choose_folder = true;
            }
            if changed {
                d.dirty_at = Some(Instant::now());
                d.status = "Saving…".into();
            }
            ui.add_space(14.0);
            ui.horizontal_wrapped(|ui| {
                if theme::small(ui, "Add custom field").clicked() {
                    custom = true;
                }
            });
            ui.add_space(8.0);
            if theme::full(ui, "Save and close", true).clicked() {
                save_explicit = true;
                close = true;
            }
        });
        if let Some(value) = copy_note {
            self.copy_secret(&value);
        }
        if read_qr {
            self.modal = Some(Modal::AddCode {
                record: Some(id.to_string()),
            });
        }
        if choose_folder {
            let current = self
                .draft
                .as_ref()
                .map(|d| d.note.folder.clone())
                .unwrap_or_default();
            self.modal = Some(Modal::ChooseFolder {
                current,
                target: FolderTarget::Draft,
            });
        }
        if generate {
            self.modal = Some(Modal::Generator);
        }
        if custom {
            self.modal = Some(Modal::CustomField {
                id: id.to_string(),
                label: String::new(),
                value: Zeroizing::new(String::new()),
                secret: true,
            });
        }
        if save_explicit && !self.save_draft(v, true) {
            close = false;
        }
        if close {
            self.deferred
                .push(Deferred::Nav(Nav::Pane(Pane::Detail(id.to_string()))));
        }
    }
}

pub fn plural(n: usize, word: &str) -> String {
    format!("{n} {word}{}", if n == 1 { "" } else { "s" })
}

/// One item in a list, with symbols for what it holds.
fn item_row(
    ui: &mut Ui,
    n: &Note,
    section: &str,
    selected: bool,
    has_code: bool,
) -> egui::Response {
    let mut marks: Vec<(&str, egui::Color32, &str)> = Vec::new();
    if n.pinned {
        marks.push(("star", colour::amber(), "Favourite"));
    }
    if has_code {
        marks.push(("code", colour::green(), "Has a login code"));
    }
    if !n.attachments.is_empty() {
        marks.push(("attach", colour::muted(), "Has files"));
    }
    let r = theme::row(ui, ("item", &n.id), selected, |ui| {
        ui.horizontal(|ui| {
            theme::avatar(ui, &n.kind, n.display_title(), 40.0);
            ui.vertical(|ui| {
                let room = if marks.is_empty() {
                    0.0
                } else {
                    8.0 + 28.0 * marks.len() as f32
                };
                ui.set_width((ui.available_width() - room).max(110.0));
                ui.spacing_mut().item_spacing.y = 2.0;
                ui.add(
                    egui::Label::new(
                        RichText::new(n.display_title())
                            .font(theme::bold(16.0))
                            .color(colour::ink()),
                    )
                    .truncate(),
                );
                let under = if section == "trash" {
                    format!("Deleted {}", crate::app::date(n.trashed_at))
                } else {
                    summary(n, section)
                };
                ui.add(
                    egui::Label::new(
                        RichText::new(under)
                            .font(theme::sans(13.5))
                            .color(colour::muted()),
                    )
                    .truncate(),
                );
            });
            if marks.is_empty() {
                return;
            }
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                for (name, tint, hint) in marks.iter().rev() {
                    let (rect, r) = ui.allocate_exact_size(Vec2::splat(20.0), egui::Sense::hover());
                    theme::glyph(ui.painter(), rect.center(), name, *tint);
                    r.on_hover_text(*hint);
                }
            });
        });
    });
    let label = std::iter::once(n.display_title().to_string())
        .chain(marks.iter().map(|m| m.2.to_lowercase()))
        .collect::<Vec<_>>()
        .join(", ");
    r.widget_info(|| egui::WidgetInfo::labeled(egui::Role::Button, true, &label));
    r
}

pub fn unix_seconds() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

#[test]
fn vault_queries_are_metadata_only_and_exclude_trash_and_folders() {
    let mut n = Note::new("login");
    n.title = "North library".into();
    n.folder = "Town".into();
    n.set_field("password", "secret-only".into());
    n.set_field("url", "https://library.example/login".into());
    n.body = "private-body".into();
    assert!(matches_item(&n, &["town", "north"]));
    assert!(matches_item(&n, &["library.example"]));
    assert!(!matches_item(&n, &["secret-only"]));
    assert!(!matches_item(&n, &["private-body"]));
    assert!(in_section(&n, "all"));
    n.trashed_at = 1;
    assert!(!in_section(&n, "all") && in_section(&n, "trash"));
    assert!(!in_section(&Note::new("folder"), "all"));
}

#[test]
fn only_ordinary_web_links_open() {
    assert_eq!(
        web("example.com/a").as_deref(),
        Some("https://example.com/a")
    );
    assert_eq!(
        web(" http://a.example ").as_deref(),
        Some("http://a.example")
    );
    for bad in [
        "",
        "file:///c:/x",
        "javascript:alert(1)",
        "localhost",
        "https://a b.com",
        "ms-settings://x.y",
    ] {
        assert_eq!(web(bad), None, "{bad}");
    }
    assert_eq!(grouped("4000001234567899"), "4000 0012 3456 7899");
    assert_eq!(grouped("12-34"), "12-34");
}
