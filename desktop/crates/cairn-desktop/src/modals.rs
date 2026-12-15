//! Dialogs and the changes they confirm.

use crate::app::{
    Action, AfterVerify, App, Deferred, FolderTarget, Modal, Nav, Page, Pane, PasswordPrompt,
    Purpose, TextAction, Work,
};
use crate::items::{TYPES, folder_label, folders};
use crate::theme::{self, GREEN, INK, MUTED, RED};
use cairn_core::crypto;
use cairn_core::note::{Note, type_name};
use eframe::egui::{self, Align, Layout, RichText, Ui};
use std::net::{IpAddr, SocketAddr};
use std::time::Instant;
use zeroize::Zeroizing;

enum Outcome {
    Keep,
    Close,
    Replace(Modal),
}

impl App {
    pub fn modals(&mut self, ctx: &egui::Context) {
        let Some(mut m) = self.modal.take() else {
            return;
        };
        let mut outcome = Outcome::Keep;
        let response = egui::Modal::new(egui::Id::unique("cairn-modal"))
            .backdrop_color(egui::Color32::from_black_alpha(70))
            .frame(theme::panel_frame())
            .show(ctx, |ui| {
                ui.set_width(440.0);
                outcome = self.modal_body(ui, &mut m);
            });
        let cancellable = !matches!(
            m,
            Modal::Pair { .. }
                | Modal::SetupPair { .. }
                | Modal::Password(PasswordPrompt { working: true, .. })
        );
        if response.should_close() && cancellable && matches!(outcome, Outcome::Keep) {
            if let Modal::Pair { conn, .. } = &m
                && let Some(h) = &self.hub
            {
                h.answer(*conn, false);
            }
            if matches!(m, Modal::SetupOffer { .. }) {
                self.cancel_setup();
            }
            outcome = Outcome::Close;
        }
        // A handler may have opened a follow-up dialog itself.
        if self.modal.is_some() {
            return;
        }
        match outcome {
            Outcome::Keep => self.modal = Some(m),
            Outcome::Close => {}
            Outcome::Replace(next) => self.modal = Some(next),
        }
    }

    fn title(ui: &mut Ui, t: &str) {
        theme::heading(ui, t, 24.0);
        ui.add_space(6.0);
    }

    fn buttons(ui: &mut Ui, cancel: &str, confirm: &str) -> (bool, bool) {
        let (mut c, mut ok) = (false, false);
        ui.add_space(12.0);
        ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
            ok = theme::primary(ui, confirm).clicked();
            c = theme::secondary(ui, cancel).clicked();
        });
        (c, ok)
    }

    fn modal_body(&mut self, ui: &mut Ui, m: &mut Modal) -> Outcome {
        match m {
            Modal::Notice { title, message } => {
                Self::title(ui, title);
                theme::text(ui, message, 15.0, INK);
                ui.add_space(10.0);
                let mut ok = false;
                ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                    ok = theme::primary(ui, "OK").clicked()
                });
                if ok { Outcome::Close } else { Outcome::Keep }
            }
            Modal::Confirm {
                title,
                message,
                confirm,
                ..
            } => {
                Self::title(ui, title);
                theme::text(ui, message, 15.0, INK);
                let (c, ok) = Self::buttons(ui, "Cancel", confirm);
                if ok {
                    let Modal::Confirm { action, .. } = std::mem::replace(m, Modal::Licences)
                    else {
                        unreachable!()
                    };
                    self.run_action(action);
                    return Outcome::Close;
                }
                if c { Outcome::Close } else { Outcome::Keep }
            }
            Modal::Text {
                title,
                hint,
                value,
                error,
                action,
            } => {
                Self::title(ui, title);
                let enter = ui.input(|i| i.key_pressed(egui::Key::Enter));
                let r = theme::input(ui, value, hint, false, 240);
                if ui.memory(|m| m.focused().is_none()) {
                    r.request_focus();
                }
                if !error.is_empty() {
                    theme::text(ui, error, 13.0, RED);
                }
                let enter = enter && (r.lost_focus() || r.has_focus());
                let (c, ok) = Self::buttons(ui, "Cancel", "Save");
                if c {
                    return Outcome::Close;
                }
                if ok || enter {
                    match self.text_action(action, value.trim()) {
                        Ok(()) => return Outcome::Close,
                        Err(e) => *error = e,
                    }
                }
                Outcome::Keep
            }
            Modal::ChooseFolder { current, target } => {
                Self::title(ui, "Move to folder");
                let mut names = vec![String::new()];
                {
                    let g = self.shared.lock().unwrap();
                    if let Some(v) = g.as_ref() {
                        names.extend(folders(&v.notes));
                    }
                }
                let mut chosen = None;
                egui::ScrollArea::vertical()
                    .max_height(320.0)
                    .show(ui, |ui| {
                        for n in &names {
                            if ui
                                .radio(
                                    current == n,
                                    RichText::new(folder_label(n)).font(theme::sans(16.0)),
                                )
                                .clicked()
                            {
                                chosen = Some(n.clone());
                            }
                        }
                    });
                let (c, new) = Self::buttons(ui, "Cancel", "New folder");
                if new {
                    return Outcome::Replace(Modal::Text {
                        title: "New folder".into(),
                        hint: "Folder name".into(),
                        value: String::new(),
                        error: String::new(),
                        action: TextAction::NewFolder {
                            assign: Some(target.clone()),
                            open: false,
                        },
                    });
                }
                if let Some(name) = chosen {
                    self.assign_folder(target.clone(), &name);
                    return Outcome::Close;
                }
                if c { Outcome::Close } else { Outcome::Keep }
            }
            Modal::ChooseType { folder } => {
                Self::title(ui, "New item");
                let mut picked = None;
                for t in TYPES {
                    if theme::full(ui, type_name(t), false).clicked() {
                        picked = Some(t);
                    }
                }
                let (c, _) = (theme::small(ui, "Cancel").clicked(), ());
                if let Some(kind) = picked {
                    let shared = self.shared.clone();
                    let mut g = shared.lock().unwrap();
                    if let Some(v) = g.as_mut() {
                        let folder = folder.clone();
                        self.create_item(v, kind, &folder);
                    }
                    return Outcome::Close;
                }
                if c { Outcome::Close } else { Outcome::Keep }
            }
            Modal::FolderItems { name, items } => {
                Self::title(ui, &format!("Items in {name}"));
                theme::muted(
                    ui,
                    "Checked items move here. Unchecking an item moves it to Unfiled.",
                );
                egui::ScrollArea::vertical()
                    .max_height(360.0)
                    .show(ui, |ui| {
                        for (_, label, on) in items.iter_mut() {
                            ui.checkbox(on, RichText::new(label.as_str()).font(theme::sans(15.0)));
                        }
                    });
                let (c, ok) = Self::buttons(ui, "Cancel", "Save selection");
                if ok {
                    let name = name.clone();
                    let picks: Vec<(String, bool)> =
                        items.iter().map(|(id, _, on)| (id.clone(), *on)).collect();
                    let shared = self.shared.clone();
                    let mut g = shared.lock().unwrap();
                    if let Some(v) = g.as_mut() {
                        self.commit(v, |all| {
                            for n in all.iter_mut() {
                                match picks.iter().find(|(id, _)| *id == n.id) {
                                    Some((_, true)) => n.folder = name.clone(),
                                    Some((_, false)) if n.folder == name => n.folder.clear(),
                                    _ => {}
                                }
                            }
                        });
                    }
                    return Outcome::Close;
                }
                if c { Outcome::Close } else { Outcome::Keep }
            }
            Modal::Password(p) => self.password_modal(ui, p),
            Modal::Copy { value } => {
                Self::title(ui, "Copy to clipboard?");
                theme::text(
                    ui,
                    "Other apps can read clipboard data. Cairn keeps this copy out of clipboard history where the system allows and clears it after 30 seconds if it is unchanged.",
                    15.0,
                    INK,
                );
                let (c, ok) = Self::buttons(ui, "Cancel", "Copy");
                if ok {
                    self.clipboard.warned = true;
                    if self.clipboard.copy(value) {
                        self.toast("Copied. Clears in 30 seconds if unchanged.");
                    } else {
                        self.toast("Clipboard unavailable. Try copying again.");
                    }
                    return Outcome::Close;
                }
                if c { Outcome::Close } else { Outcome::Keep }
            }
            Modal::SetupPair { name, code, answer } => {
                Self::title(ui, &format!("Transfer with {name}?"));
                theme::text(
                    ui,
                    "Confirm only if both screens show the same code.",
                    15.0,
                    INK,
                );
                ui.label(
                    RichText::new(code.as_str())
                        .font(theme::mono(44.0))
                        .color(GREEN),
                );
                let (cancel, ok) = Self::buttons(ui, "Codes don't match", "Codes match");
                if cancel || ok {
                    let _ = answer.send(ok);
                    if cancel {
                        self.cancel_setup();
                    }
                    return Outcome::Close;
                }
                Outcome::Keep
            }
            Modal::SetupOffer {
                addresses,
                bluetooth,
            } => {
                Self::title(ui, "Set up another device");
                theme::text(
                    ui,
                    "On the new device choose Use an existing vault. Enter this transfer address, compare the code on both screens, then unlock with the existing password. The offer expires after two minutes.",
                    15.0,
                    INK,
                );
                theme::text(ui, addresses, 16.0, GREEN);
                if *bluetooth {
                    theme::text(
                        ui,
                        "Bluetooth is also available. Pair both devices in system Bluetooth settings first.",
                        14.0,
                        MUTED,
                    );
                } else if cairn_core::bluetooth::supported()
                    && theme::secondary(ui, "Also allow Bluetooth").clicked()
                {
                    self.offer_setup(true);
                    return Outcome::Close;
                }
                if theme::secondary(ui, "Stop transfer").clicked() {
                    self.cancel_setup();
                    return Outcome::Close;
                }
                Outcome::Keep
            }
            Modal::Pair { conn, name, code } => {
                Self::title(ui, &format!("Pair with {name}?"));
                theme::text(
                    ui,
                    &format!(
                        "Check that {name} shows this code. Confirm only if both codes match."
                    ),
                    15.0,
                    INK,
                );
                ui.add_space(10.0);
                ui.vertical_centered(|ui| {
                    ui.label(
                        RichText::new(code.as_str())
                            .font(theme::mono(44.0))
                            .color(GREEN),
                    );
                });
                ui.add_space(6.0);
                theme::text(
                    ui,
                    "After pairing, both devices copy the items the other is missing and keep each other up to date.",
                    13.0,
                    MUTED,
                );
                let (c, ok) = Self::buttons(ui, "Codes don't match", "Codes match");
                if let Some(h) = &self.hub {
                    if ok {
                        h.answer(*conn, true);
                        return Outcome::Replace(Modal::Notice {
                            title: "Waiting for the other device".into(),
                            message: format!(
                                "Confirm the code on {name} too. Syncing starts as soon as both sides confirm."
                            ),
                        });
                    }
                    if c {
                        h.answer(*conn, false);
                        return Outcome::Close;
                    }
                }
                Outcome::Keep
            }
            Modal::PendingPassword(nav) => {
                Self::title(ui, "Save password changes?");
                theme::text(
                    ui,
                    "Your password has not been changed yet. Save it now, or discard this password edit. Other fields save automatically.",
                    15.0,
                    INK,
                );
                ui.add_space(12.0);
                let (mut keep, mut discard, mut save) = (false, false, false);
                ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                    save = theme::primary(ui, "Save changes").clicked();
                    discard = theme::secondary(ui, "Discard password").clicked();
                    keep = theme::secondary(ui, "Keep editing").clicked();
                });
                if save || discard {
                    let nav = nav.clone();
                    if save {
                        let shared = self.shared.clone();
                        let mut g = shared.lock().unwrap();
                        let saved = g
                            .as_mut()
                            .map(|v| self.save_draft(v, true))
                            .unwrap_or(false);
                        if !saved {
                            return Outcome::Close;
                        }
                    } else if let Some(d) = self.draft.as_mut() {
                        *d.password = d.note.field("password").to_string();
                    }
                    self.deferred.push(Deferred::Nav(nav));
                    return Outcome::Close;
                }
                if keep { Outcome::Close } else { Outcome::Keep }
            }
            Modal::CustomField {
                id,
                label,
                value,
                secret,
            } => {
                Self::title(ui, "Custom field");
                theme::input(ui, label, "Field label", false, 200);
                theme::input(ui, value, "Value", *secret, cairn_core::codec::MAX_FIELD);
                ui.checkbox(
                    secret,
                    RichText::new("Keep field hidden").font(theme::sans(15.0)),
                );
                let (c, ok) = Self::buttons(ui, "Cancel", "Add");
                if ok {
                    let l = label.trim().to_string();
                    if l.is_empty() {
                        return Outcome::Keep;
                    }
                    let key = format!("{}{}", if *secret { "secret:" } else { "text:" }, l);
                    match self.draft.as_mut().filter(|d| d.id == *id) {
                        Some(d) if d.note.has_field(&key) || d.note.fields.len() >= 64 => {
                            return Outcome::Replace(Modal::Notice {
                                title: "Field already exists or item is full".into(),
                                message: "Choose another label or remove an unused value.".into(),
                            });
                        }
                        Some(d) => {
                            d.note.set_field(&key, value.to_string());
                            d.dirty_at = Some(Instant::now());
                        }
                        None => {}
                    }
                    return Outcome::Close;
                }
                if c { Outcome::Close } else { Outcome::Keep }
            }
            Modal::Import { items, skipped } => {
                Self::title(ui, "Import these items?");
                theme::text(
                    ui,
                    &format!(
                        "{} items read. {} existing IDs will be skipped. Existing items will not be overwritten.",
                        items.len(),
                        skipped
                    ),
                    15.0,
                    INK,
                );
                let (c, ok) = Self::buttons(ui, "Cancel", "Import");
                if ok {
                    let records = std::mem::take(items);
                    let shared = self.shared.clone();
                    let mut g = shared.lock().unwrap();
                    if let Some(v) = g.as_mut() {
                        let saved = self.commit(v, |all| {
                            for n in records {
                                if !all.iter().any(|x| x.id == n.id) {
                                    all.push(n);
                                }
                            }
                        });
                        if saved {
                            self.toast(
                                "Import complete. Imported items are encrypted in this vault.",
                            );
                        }
                    }
                    return Outcome::Close;
                }
                if c { Outcome::Close } else { Outcome::Keep }
            }
            Modal::Generator => {
                Self::title(ui, "Generator");
                if self.generator_ui(ui, true) {
                    if let Some(d) = self.draft.as_mut() {
                        *d.password = self.generator.output.to_string();
                        d.show_password = true;
                        d.status = "Password not saved · choose Save changes".into();
                    }
                    return Outcome::Close;
                }
                ui.add_space(6.0);
                if theme::small(ui, "Close").clicked() {
                    Outcome::Close
                } else {
                    Outcome::Keep
                }
            }
            Modal::Licences => {
                Self::title(ui, "Open-source licences");
                egui::ScrollArea::vertical()
                    .max_height(420.0)
                    .show(ui, |ui| {
                        ui.label(
                            RichText::new(include_str!("../NOTICES.txt"))
                                .font(theme::sans(13.0))
                                .color(INK),
                        );
                    });
                ui.add_space(8.0);
                if theme::primary(ui, "Close").clicked() {
                    Outcome::Close
                } else {
                    Outcome::Keep
                }
            }
        }
    }

    fn password_modal(&mut self, ui: &mut Ui, p: &mut PasswordPrompt) -> Outcome {
        Self::title(ui, &p.title);
        let two = matches!(p.purpose, Purpose::NewMaster | Purpose::Transfer(_));
        let (hint1, hint2) = match p.purpose {
            Purpose::NewMaster => ("New master password", "Confirm new password"),
            Purpose::Transfer(_) => ("New transfer password", "Confirm transfer password"),
            Purpose::ImportFile(_) => ("File password", ""),
            Purpose::Verify(_) => ("Master password", ""),
        };
        let pressed = ui.input(|i| i.key_pressed(egui::Key::Enter));
        let r1 = theme::input(ui, &mut p.first, hint1, true, 1024);
        if !p.working && ui.memory(|m| m.focused().is_none()) {
            r1.request_focus();
        }
        let mut enter = pressed && (r1.lost_focus() || r1.has_focus());
        if two {
            let r2 = theme::input(ui, &mut p.second, hint2, true, 1024);
            enter |= pressed && (r2.lost_focus() || r2.has_focus());
        }
        let note = match p.purpose {
            Purpose::NewMaster => {
                "Use 12+ characters. Older backups keep their old password. Paired devices are unaffected."
            }
            Purpose::Transfer(_) => {
                "Use a separate password of 12+ characters. The recipient needs it."
            }
            Purpose::ImportFile(_) => "Enter the password the file was saved with.",
            Purpose::Verify(_) => "",
        };
        if p.working {
            theme::text(ui, "Checking password…", 13.0, MUTED);
        } else if !p.error.is_empty() {
            theme::text(ui, &p.error, 13.0, RED);
        } else if !note.is_empty() {
            theme::text(ui, note, 13.0, MUTED);
        }
        let (c, ok) = Self::buttons(ui, "Cancel", "Continue");
        if c && !p.working {
            return Outcome::Close;
        }
        if !(ok || enter) || p.working {
            return Outcome::Keep;
        }
        if two && (p.first.chars().count() < 12 || *p.first != *p.second) {
            p.error = "Use 12+ characters and enter the same password twice.".into();
            return Outcome::Keep;
        }
        let password = std::mem::take(&mut p.first);
        p.second = Zeroizing::new(String::new());
        p.working = true;
        p.error.clear();
        match &mut p.purpose {
            Purpose::Verify(after) => {
                let (key, salt) = {
                    let g = self.shared.lock().unwrap();
                    let Some(v) = g.as_ref() else {
                        return Outcome::Close;
                    };
                    (Zeroizing::new(*v.key()), v.salt)
                };
                let after = after.clone();
                self.spawn(move || {
                    let candidate = crypto::derive(password.as_bytes(), &salt);
                    Work::Verified(crypto::same_key(&candidate, &key), after)
                });
            }
            Purpose::NewMaster => self.spawn(move || {
                let salt = crypto::random_salt();
                Work::NewKey(crypto::derive(password.as_bytes(), &salt), salt)
            }),
            Purpose::Transfer(id) => {
                let id = id.clone();
                self.spawn(move || {
                    let salt = crypto::random_salt();
                    Work::TransferKey(id, crypto::derive(password.as_bytes(), &salt), salt)
                })
            }
            Purpose::ImportFile(bytes) => {
                let bytes = bytes.clone();
                self.spawn(move || {
                    let r = crate::vault::open(password, Some(bytes)).map(|o| o.notes.clone());
                    Work::Imported(r)
                })
            }
        }
        Outcome::Keep
    }

    pub fn after_verify(&mut self, after: AfterVerify) {
        match after {
            AfterVerify::ChangeMaster => {
                self.modal = Some(Modal::Password(PasswordPrompt {
                    title: "Change master password".into(),
                    purpose: Purpose::NewMaster,
                    first: Zeroizing::new(String::new()),
                    second: Zeroizing::new(String::new()),
                    error: String::new(),
                    working: false,
                }))
            }
            AfterVerify::ExportCsv => {
                self.modal = Some(Modal::Confirm {
                    title: "Export unencrypted CSV?".into(),
                    message: "This exposes live text fields to the chosen file. Attachments and history are excluded. Use an encrypted backup for a complete copy. Avoid opening untrusted CSV in a spreadsheet, which can interpret formulas.".into(),
                    confirm: "Choose destination".into(),
                    action: Action::ExportCsv,
                })
            }
            AfterVerify::ExportAttachment(item, aid) => {
                let found = {
                    let g = self.shared.lock().unwrap();
                    g.as_ref()
                        .and_then(|v| v.find(&item))
                        .and_then(|n| n.attachments.iter().find(|a| a.id == aid))
                        .map(|a| (a.name.clone(), Zeroizing::new(a.data.clone())))
                };
                if let Some((name, data)) = found
                    && let Some(path) = rfd::FileDialog::new().set_file_name(&name).save_file() {
                        match cairn_core::store::write_export(&path, &data) {
                            Ok(()) => self.toast("Saved decrypted copy"),
                            Err(_) => self.notice("Could not save file", "Check the destination and try again."),
                        }
                    }
            }
        }
    }

    pub(crate) fn run_action(&mut self, action: Action) {
        let shared = self.shared.clone();
        let mut g = shared.lock().unwrap();
        let Some(v) = g.as_mut() else { return };
        match action {
            #[cfg(windows)]
            Action::TrashRecord(id, modified) => {
                if v.busy.contains(&id)
                    || !v
                        .find(&id)
                        .is_some_and(|n| n.modified == modified && n.trashed_at == 0)
                {
                    self.toast("Item changed. Check the latest version first.");
                    return;
                }
                let mut n = v.find(&id).unwrap().clone();
                n.trashed_at = cairn_core::note::now_ms();
                if self.store(v, n) {
                    if matches!(&self.pane,Pane::Detail(key)|Pane::History(key) if key==&id) {
                        self.pane = Pane::Empty;
                    }
                    self.toast("Moved to Vault → Trash.");
                }
            }
            Action::TrashNote(id) => {
                if self.note.as_ref().is_some_and(|d| d.id == id) && self.flush_note_now(v) {
                    if let Some(mut n) = v.find(&id).cloned() {
                        n.trashed_at = cairn_core::note::now_ms();
                        if !self.store(v, n) {
                            return;
                        }
                        self.toast("Moved to Vault → Trash.");
                    }
                    self.deferred.push(Deferred::Nav(Nav::Note(None)));
                }
            }
            Action::DeletePermanently(id) => {
                if self.commit(v, |all| all.retain(|n| n.id != id)) {
                    self.deferred.push(Deferred::Nav(Nav::Pane(Pane::Empty)));
                }
            }
            Action::DeleteFolder(name) => {
                if self.commit(v, |all| {
                    for n in all.iter_mut() {
                        if n.folder == name {
                            n.folder.clear();
                        }
                    }
                    all.retain(|n| !(n.kind == "folder" && n.title == name));
                }) {
                    self.deferred.push(Deferred::Nav(Nav::Go(Page::Folders)));
                }
            }
            Action::ExportCsv => {
                let text = Zeroizing::new(cairn_core::csv::write(&v.notes));
                drop(g);
                self.save_file("Cairn-export.csv", "CSV", "csv", text.as_bytes());
            }
            Action::RemoveAttachment(item, aid) => {
                if let Some(mut c) = v.find(&item).cloned() {
                    c.attachments.retain(|a| a.id != aid);
                    self.store(v, c);
                }
            }
            Action::RemovePeer(k) => self.deferred.push(Deferred::RemovePeer(k)),
        }
    }

    fn assign_folder(&mut self, target: FolderTarget, name: &str) {
        match target {
            FolderTarget::Draft => {
                if let Some(d) = self.draft.as_mut() {
                    d.note.folder = name.to_string();
                    d.dirty_at = Some(Instant::now());
                }
            }
            FolderTarget::Item(id) => {
                let shared = self.shared.clone();
                let mut g = shared.lock().unwrap();
                if let Some(v) = g.as_mut()
                    && let Some(mut c) = v.find(&id).cloned()
                {
                    c.folder = name.to_string();
                    self.store(v, c);
                }
            }
        }
    }

    fn text_action(&mut self, action: &TextAction, value: &str) -> Result<(), String> {
        match action {
            TextAction::NewFolder { assign, open } => {
                self.check_folder_name(value, "")?;
                let shared = self.shared.clone();
                {
                    let mut g = shared.lock().unwrap();
                    let v = g.as_mut().ok_or("Locked")?;
                    let mut marker = Note::new("folder");
                    marker.title = value.to_string();
                    if !self.store(v, marker) {
                        return Err("Could not save folder. Check storage.".into());
                    }
                }
                if let Some(t) = assign {
                    self.assign_folder(t.clone(), value);
                }
                if *open {
                    self.deferred
                        .push(Deferred::Nav(Nav::Go(Page::Folder(value.to_string()))));
                }
                Ok(())
            }
            TextAction::RenameFolder(old) => {
                self.check_folder_name(value, old)?;
                let shared = self.shared.clone();
                let mut g = shared.lock().unwrap();
                let v = g.as_mut().ok_or("Locked")?;
                let (old, new) = (old.clone(), value.to_string());
                let saved = self.commit(v, |all| {
                    for n in all.iter_mut() {
                        if n.folder == old {
                            n.folder = new.clone();
                        }
                        if n.kind == "folder" && n.title == old {
                            n.title = new.clone();
                        }
                    }
                });
                if saved {
                    self.page = Page::Folder(value.to_string());
                }
                Ok(())
            }
            TextAction::ManualPair => {
                let addr: SocketAddr = value
                    .parse()
                    .or_else(|_| {
                        value
                            .parse::<IpAddr>()
                            .map(|ip| SocketAddr::new(ip, cairn_core::hub::DEFAULT_PORT))
                    })
                    .map_err(|_| "Enter an address like 192.168.1.20:47812".to_string())?;
                if !cairn_core::hub::allowed(addr.ip()) {
                    return Err("Only local network addresses can be paired.".into());
                }
                let hub = self.hub.as_ref().ok_or("Turn on sync first.")?;
                hub.pair_with(addr.ip(), addr.port());
                self.toast("Connecting. Open pairing on the other computer first.");
                Ok(())
            }
            TextAction::DeviceName => {
                if value.is_empty() {
                    return Err("Choose a name".into());
                }
                self.deferred.push(Deferred::Rename(value.to_string()));
                Ok(())
            }
        }
    }

    fn check_folder_name(&self, name: &str, old: &str) -> Result<(), String> {
        if name.is_empty()
            || name.eq_ignore_ascii_case("No folder")
            || name.eq_ignore_ascii_case("Unfiled")
        {
            return Err("Choose a folder name".into());
        }
        if cairn_core::codec::utf16_len(name) > 240 {
            return Err("Use a shorter name".into());
        }
        let g = self.shared.lock().unwrap();
        let taken = g
            .as_ref()
            .map(|v| {
                folders(&v.notes).iter().any(|f| {
                    f.to_lowercase() == name.to_lowercase()
                        && f.to_lowercase() != old.to_lowercase()
                })
            })
            .unwrap_or(false);
        if taken {
            Err("A folder with this name already exists".into())
        } else {
            Ok(())
        }
    }
}
