//! Notes: the notebook list and a distraction-free editor that saves after a short typing pause.

use crate::app::{App, Deferred, Nav};
use crate::theme::{self, INK, LINE, MUTED};
use crate::vault::Unlocked;
use cairn_core::note::{self, Note};
use eframe::egui::{self, Align, Layout, RichText, TextEdit, Ui, Vec2};
use std::time::Instant;

impl App {
    pub fn notes_page(&mut self, ui: &mut Ui, v: &mut Unlocked) {
        self.header(ui, "Notes", "Your private notebook");
        let h = ui.available_height();
        let wide = ui.available_width() >= 860.0;
        if wide {
            let list_w = (ui.available_width() * 0.36).clamp(300.0, 400.0);
            ui.horizontal_top(|ui| {
                ui.allocate_ui_with_layout(
                    Vec2::new(list_w, h),
                    Layout::top_down(Align::Min),
                    |ui| {
                        ui.set_min_height(h);
                        self.note_list(ui, v)
                    },
                );
                ui.add_space(18.0);
                ui.allocate_ui_with_layout(
                    Vec2::new(ui.available_width(), h),
                    Layout::top_down(Align::Min),
                    |ui| {
                        ui.set_min_height(h);
                        self.note_editor(ui, v)
                    },
                );
            });
        } else if self.note.is_some() {
            self.note_editor(ui, v);
        } else {
            self.note_list(ui, v);
        }
    }

    fn note_list(&mut self, ui: &mut Ui, v: &mut Unlocked) {
        theme::input(ui, &mut self.query, "Search your notes", false, 240);
        ui.add_space(8.0);
        let q = self.query.to_lowercase();
        let open_id = self.note.as_ref().map(|n| n.id.clone()).unwrap_or_default();
        let mut notes: Vec<&Note> = v
            .notes
            .iter()
            .filter(|n| n.kind == "note" && n.trashed_at == 0)
            .collect();
        let any = !notes.is_empty();
        notes.retain(|n| n.title.to_lowercase().contains(&q) || n.body.to_lowercase().contains(&q));
        notes.sort_by(|a, b| b.pinned.cmp(&a.pinned).then(b.modified.cmp(&a.modified)));
        let mut open = None;
        egui::ScrollArea::vertical()
            .id_salt("notes")
            .max_height(ui.available_height() - 58.0)
            .auto_shrink([false, false])
            .show(ui, |ui| {
                for n in &notes {
                    // The open note shows its unsaved title and text.
                    let (title, body) = match &self.note {
                        Some(d) if d.id == n.id => (d.title.as_str(), d.body.as_str()),
                        _ => (n.title.as_str(), n.body.as_str()),
                    };
                    let r = theme::card(ui, open_id == n.id, |ui| {
                        let t = if title.trim().is_empty() {
                            "Untitled note"
                        } else {
                            title
                        };
                        ui.label(RichText::new(t).font(theme::serif(21.0)).color(INK));
                        let preview: String = if body.trim().is_empty() {
                            "Start writing…".into()
                        } else {
                            body.lines().take(2).collect::<Vec<_>>().join(" ")
                        };
                        ui.add(
                            egui::Label::new(
                                RichText::new(preview).font(theme::sans(14.0)).color(MUTED),
                            )
                            .truncate(),
                        );
                        ui.add_space(6.0);
                        theme::text(
                            ui,
                            &format!(
                                "{}{}",
                                if n.pinned { "Pinned · " } else { "" },
                                crate::app::date(n.modified)
                            ),
                            11.0,
                            MUTED,
                        );
                    });
                    if r.clicked() && open_id != n.id {
                        open = Some(n.id.clone());
                    }
                }
                if notes.is_empty() {
                    ui.add_space(24.0);
                    theme::heading(
                        ui,
                        if any {
                            "No matching notes"
                        } else {
                            "No notes yet"
                        },
                        26.0,
                    );
                    theme::text(
                        ui,
                        if any {
                            "Try a different word or clear the search."
                        } else {
                            "Choose New note to start writing."
                        },
                        15.0,
                        MUTED,
                    );
                }
            });
        if let Some(id) = open {
            self.deferred.push(Deferred::Nav(Nav::Note(Some(id))));
        }
        ui.add_space(8.0);
        if theme::full(ui, "New note", true).clicked() {
            if v.notes.len() >= cairn_core::codec::MAX_NOTES {
                self.notice("Notebook is full", "Delete a note before creating another.");
            } else {
                let n = Note::new("note");
                let id = n.id.clone();
                if self.store(v, n) {
                    self.deferred.push(Deferred::Nav(Nav::Note(Some(id))));
                }
            }
        }
    }

    fn note_editor(&mut self, ui: &mut Ui, v: &mut Unlocked) {
        let Some(id) = self.note.as_ref().map(|n| n.id.clone()) else {
            ui.add_space(60.0);
            ui.vertical_centered(|ui| {
                theme::heading(ui, "Nothing open", 26.0);
                theme::text(ui, "Choose a note or start a new one.", 15.0, MUTED);
            });
            return;
        };
        let Some(stored) = v.find(&id).cloned() else {
            self.note = None;
            return;
        };
        let mut done = false;
        let mut pin = false;
        let mut delete = false;
        theme::panel_frame().show(ui, |ui| {
            ui.set_width(ui.available_width());
            ui.set_min_height(ui.available_height() - 46.0);
            let d = self.note.as_mut().unwrap();
            ui.horizontal(|ui| {
                if theme::small(ui, "Done").clicked() {
                    done = true;
                }
                theme::text(ui, &d.status, 12.0, MUTED);
                ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                    if theme::small(ui, "Delete").clicked() {
                        delete = true;
                    }
                    if theme::small(ui, if stored.pinned { "Unpin" } else { "Pin" }).clicked() {
                        pin = true;
                    }
                });
            });
            ui.add_space(12.0);
            let w = ui.available_width();
            let title = ui.add(
                TextEdit::multiline(&mut d.title)
                    .hint_text(RichText::new("Title").color(MUTED))
                    .font(theme::serif(30.0))
                    .text_color(INK)
                    .char_limit(cairn_core::codec::MAX_TITLE)
                    .desired_rows(1)
                    .frame(egui::Frame::NONE)
                    .desired_width(w),
            );
            if d.title.contains('\n') {
                d.title = d.title.replace('\n', " ");
            }
            if std::mem::take(&mut d.focus_title) {
                title.request_focus();
            }
            ui.add_space(4.0);
            let (r, _) = ui.allocate_exact_size(Vec2::new(w, 1.0), egui::Sense::hover());
            ui.painter().rect_filled(r, 0.0, LINE);
            ui.add_space(8.0);
            let mut body_changed = false;
            egui::ScrollArea::vertical()
                .id_salt("note-body")
                .auto_shrink([false, false])
                .show(ui, |ui| {
                    let rows = ((ui.available_height() / 26.0) as usize).max(8);
                    let mut job_font = theme::sans(17.0);
                    job_font.size = 17.0;
                    body_changed = ui
                        .add(
                            TextEdit::multiline(&mut d.body)
                                .hint_text(RichText::new("Start writing…").color(MUTED))
                                .font(job_font)
                                .text_color(INK)
                                .char_limit(cairn_core::codec::MAX_BODY)
                                .desired_rows(rows)
                                .frame(egui::Frame::NONE)
                                .desired_width(w - 8.0),
                        )
                        .changed();
                });
            if title.changed() || body_changed {
                d.dirty_at = Some(Instant::now());
                d.status = "Saving…".into();
            }
        });
        if pin {
            self.flush_note_now(v);
            if let Some(mut n) = v.find(&id).cloned() {
                n.pinned = !n.pinned;
                self.store(v, n);
            }
        }
        if delete {
            self.flush_note_now(v);
            if let Some(mut n) = v.find(&id).cloned() {
                n.trashed_at = note::now_ms();
                if self.store(v, n) {
                    self.toast("Moved to Trash in the Vault.");
                    self.deferred.push(Deferred::Nav(Nav::Note(None)));
                }
            }
        }
        if done {
            self.deferred.push(Deferred::Nav(Nav::Note(None)));
        }
    }

    /// Saves the open note while the vault guard is already held.
    fn flush_note_now(&mut self, v: &mut Unlocked) {
        let Some(d) = self.note.as_mut() else { return };
        if d.dirty_at.take().is_none() {
            return;
        }
        if let Some(mut n) = v.find(&d.id).cloned() {
            n.title = d.title.clone();
            n.body = d.body.clone();
            n.modified = note::now_ms();
            if v.upsert(n).is_ok() {
                d.status = "Saved on this computer".into();
                if let Some(h) = &self.hub {
                    h.local_changed();
                }
            }
        }
    }
}
