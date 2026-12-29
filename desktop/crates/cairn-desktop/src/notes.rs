//! Notes: the notebook list and a distraction-free editor that saves after a short typing pause.

use crate::app::{Action, App, Deferred, Modal, Nav};
use crate::theme::{self, colour};
use crate::vault::Unlocked;
use cairn_core::note::{self, Note};
use eframe::egui::{self, Align, Layout, RichText, TextEdit, Ui, Vec2};
use std::time::Instant;

pub(crate) fn words(body: &str) -> usize {
    body.split_whitespace()
        .filter(|s| s.chars().any(char::is_alphanumeric))
        .count()
}

fn preview(body: &str, terms: &[&str]) -> String {
    let start = if body.len() > 160 && !terms.is_empty() {
        let lower = body.to_lowercase();
        terms
            .iter()
            .find_map(|term| lower.find(term))
            .map(|byte| lower[..byte].chars().count().saturating_sub(28))
            .unwrap_or(0)
    } else {
        0
    };
    let text: String = body.chars().skip(start).take(180).collect();
    let excerpt = text.split_whitespace().collect::<Vec<_>>().join(" ");
    if start > 0 {
        format!("…{excerpt}")
    } else {
        excerpt
    }
}

impl App {
    pub fn notes_page(&mut self, ui: &mut Ui, v: &mut Unlocked) {
        self.header(ui, "Notes", "");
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
        self.search(ui, "Search your notes");
        ui.horizontal_wrapped(|ui| {
            if theme::tab(ui, "Pinned", self.pinned_only)
                .on_hover_text("Show pinned notes only")
                .clicked()
            {
                self.pinned_only = !self.pinned_only;
            }
            if theme::small(ui, if self.alphabetical { "A–Z" } else { "Recent" })
                .on_hover_text("Switch between title and last edit")
                .clicked()
            {
                self.alphabetical = !self.alphabetical;
            }
        });
        ui.add_space(8.0);
        let q = self.query.to_lowercase();
        let open_id = self.note.as_ref().map(|n| n.id.clone()).unwrap_or_default();
        let mut notes: Vec<&Note> = v
            .notes
            .iter()
            .filter(|n| n.kind == "note" && n.trashed_at == 0)
            .collect();
        let any = !notes.is_empty();
        let terms: Vec<_> = q.split_whitespace().collect();
        notes.retain(|n| {
            (!self.pinned_only || n.pinned)
                && (terms.is_empty()
                    || crate::items::matches(&format!("{} {}", n.title, n.body), &terms))
        });
        notes.sort_by(|a, b| {
            b.pinned.cmp(&a.pinned).then_with(|| {
                if self.alphabetical {
                    a.title.to_lowercase().cmp(&b.title.to_lowercase())
                } else {
                    b.modified.cmp(&a.modified)
                }
            })
        });
        theme::muted(ui, &crate::items::plural(notes.len(), "note"));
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
                        ui.label(
                            RichText::new(t)
                                .font(theme::serif(21.0))
                                .color(colour::ink()),
                        );
                        let preview: String = if body.trim().is_empty() {
                            "Start writing…".into()
                        } else {
                            preview(body, &terms)
                        };
                        ui.add(
                            egui::Label::new(
                                RichText::new(preview)
                                    .font(theme::sans(14.0))
                                    .color(colour::muted()),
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
                            colour::muted(),
                        );
                    });
                    #[cfg(windows)]
                    self.record_menu(&r, n, true);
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
                        if self.pinned_only {
                            "Turn off Pinned or pin a note to see it here."
                        } else if any {
                            "Try a different word or clear the search."
                        } else {
                            "Choose New note to start writing."
                        },
                        15.0,
                        colour::muted(),
                    );
                }
            });
        if let Some(id) = open {
            self.deferred.push(Deferred::Nav(Nav::Note(Some(id))));
        }
        ui.add_space(8.0);
        if theme::full(ui, "New note", true)
            .on_hover_text("Ctrl+N")
            .clicked()
        {
            self.deferred.push(Deferred::Nav(Nav::NewNote));
        }
    }

    fn note_editor(&mut self, ui: &mut Ui, v: &mut Unlocked) {
        let Some(id) = self.note.as_ref().map(|n| n.id.clone()) else {
            ui.add_space(60.0);
            ui.vertical_centered(|ui| {
                theme::heading(ui, "Nothing open", 26.0);
                theme::text(
                    ui,
                    "Choose a note or start a new one.",
                    15.0,
                    colour::muted(),
                );
            });
            return;
        };
        let pinned = v.find(&id).is_some_and(|stored| stored.pinned);
        let mut copy = None;
        let mut save = false;
        let mut done = false;
        let mut pin = false;
        let mut delete = false;
        theme::panel_frame().show(ui, |ui| {
            ui.set_width(ui.available_width());
            ui.set_min_height(ui.available_height() - 46.0);
            let d = self.note.as_mut().unwrap();
            ui.horizontal_wrapped(|ui| {
                if ui.available_width() < 420.0 {
                    ui.spacing_mut().button_padding.x = 8.0;
                    ui.spacing_mut().item_spacing.x = 6.0;
                }
                if theme::small_primary(ui, "Done").clicked() {
                    done = true;
                }
                if theme::small(ui, "Copy note")
                    .on_hover_text("Copy the body, or the title if the body is empty")
                    .clicked()
                {
                    copy = Some(if d.body.is_empty() {
                        d.title.clone()
                    } else {
                        d.body.clone()
                    });
                }
                if theme::small(ui, if pinned { "Unpin" } else { "Pin" }).clicked() {
                    pin = true;
                }
                if theme::small(ui, "Aa")
                    .on_hover_text("Change reading size")
                    .clicked()
                {
                    self.reading_size = if self.reading_size >= 23.0 {
                        17.0
                    } else {
                        self.reading_size + 3.0
                    };
                }
                if theme::destructive(ui, "Delete").clicked() {
                    delete = true;
                }
            });
            ui.horizontal_wrapped(|ui| {
                let failed = d.status.starts_with("Not saved");
                theme::text(
                    ui,
                    &d.status,
                    13.0,
                    if failed {
                        colour::red()
                    } else {
                        colour::muted()
                    },
                );
                if failed && theme::small(ui, "Retry").clicked() {
                    save = true;
                }
                theme::muted(ui, &crate::items::plural(d.words, "word"));
            });
            ui.add_space(8.0);
            let w = ui.available_width();
            let title = ui.add(
                TextEdit::multiline(&mut d.title)
                    .id(egui::Id::unique(("note-title", &id)))
                    .hint_text(RichText::new("Title").color(colour::muted()))
                    .font(theme::serif(30.0))
                    .text_color(colour::ink())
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
            ui.painter().rect_filled(r, 0.0, colour::line());
            ui.add_space(8.0);
            let mut body_changed = false;
            egui::ScrollArea::vertical()
                .id_salt(("body-scroll", &id))
                .auto_shrink([false, false])
                .show(ui, |ui| {
                    let rows = ((ui.available_height() / 26.0) as usize).max(8);
                    let job_font = theme::sans(self.reading_size);
                    body_changed = ui
                        .add(
                            TextEdit::multiline(&mut d.body)
                                .id(egui::Id::unique(("note-body", &id)))
                                .hint_text(RichText::new("Start writing…").color(colour::muted()))
                                .font(job_font)
                                .text_color(colour::ink())
                                .char_limit(cairn_core::codec::MAX_BODY)
                                .desired_rows(rows)
                                .frame(egui::Frame::NONE)
                                .desired_width(w - 8.0),
                        )
                        .changed();
                });
            if body_changed {
                d.words = words(&d.body);
            }
            if title.changed() || body_changed {
                d.dirty_at = Some(Instant::now());
                d.status = "Saving…".into();
            }
        });
        if let Some(text) = copy {
            self.copy_secret(&text);
        }
        if (save || pin) && !self.flush_note_now(v) {
            return;
        }
        if pin {
            if let Some(mut n) = v.find(&id).cloned() {
                n.pinned = !n.pinned;
                n.modified = note::now_ms();
                self.store(v, n);
            } else {
                self.toast("Write something before pinning this note.");
            }
        }
        if delete {
            self.modal = Some(Modal::Confirm {
                title: "Move this note to Trash?".into(),
                message: "You can restore the note from Vault → Trash.".into(),
                confirm: "Move to Trash".into(),
                action: Action::TrashNote(id),
            });
        }
        if done {
            self.deferred.push(Deferred::Nav(Nav::Note(None)));
        }
    }

    /// Saves the open note while the vault guard is already held.
    pub fn flush_note_now(&mut self, v: &mut Unlocked) -> bool {
        let Some(d) = self.note.as_mut() else {
            return true;
        };
        if d.dirty_at.is_none() {
            return true;
        }
        if d.fresh && d.title.trim().is_empty() && d.body.trim().is_empty() {
            d.status = "New note".into();
            d.dirty_at = None;
            return true;
        }
        let mut n = if d.fresh {
            let mut n = Note::new("note");
            n.id = d.id.clone();
            n
        } else if let Some(n) = v.find(&d.id) {
            n.clone()
        } else {
            d.status = "Not saved. The original note is unavailable.".into();
            return false;
        };
        n.title = d.title.clone();
        n.body = d.body.clone();
        n.modified = note::now_ms();
        let mut changes = Vec::new();
        if let (Some(base), Some(now)) = (&d.base, v.find(&d.id))
            && now != base
        {
            // Only the title and text are edited here; everything else follows the stored note.
            let mut mine = base.clone();
            mine.title = n.title.clone();
            mine.body = n.body.clone();
            mine.modified = n.modified;
            let (merged, other) = cairn_core::merge::rebase(base, &mine, now);
            changes.extend(other);
            n = merged;
        }
        let saved = n.clone();
        changes.push(n);
        if v.transaction(|all| cairn_core::merge::apply(all, changes, &[]))
            .is_err()
        {
            d.status = "Not saved. Check storage or shorten this note.".into();
            return false;
        }
        // Text not edited here follows the other device, so the next save cannot undo it.
        if let Some(base) = &d.base {
            if d.title == base.title {
                d.title = saved.title.clone();
            }
            if d.body == base.body {
                d.body = saved.body.clone();
            }
        }
        d.base = Some(saved);
        d.fresh = false;
        d.dirty_at = None;
        d.status = "Saved on this computer".into();
        if let Some(h) = &self.hub {
            h.local_changed();
        }
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn excerpt_finds_body_hits_and_preserves_character_boundaries() {
        let content = format!("{}\nBridge café", "日".repeat(300));
        let hit = preview(&content, &["café"]);
        assert!(hit.contains("Bridge café") && hit.starts_with('…'));
        assert!(preview(&content, &[]).chars().count() <= 180);
        assert_eq!(words("  café   ·  東京\nthree"), 3);
    }
}
