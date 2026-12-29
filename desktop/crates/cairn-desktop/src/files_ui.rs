//! Files on an item, and previews that never write anything readable to disk.

use crate::app::{Action, App, Deferred, Modal, TextAction};
use crate::theme::{self, colour};
use crate::vault::Unlocked;
use cairn_core::files::{self, Ref};
use cairn_core::note::{Attachment, Note};
use eframe::egui::{self, Align, Layout, RichText, Ui, Vec2};
use zeroize::Zeroizing;

pub enum Preview {
    Picture(egui::TextureHandle),
    Text(Zeroizing<String>),
}

fn extension(name: &str) -> String {
    name.rsplit_once('.')
        .map(|(_, e)| e.to_lowercase())
        .unwrap_or_default()
}

pub fn kind(a: &Attachment) -> &'static str {
    let e = extension(&a.name);
    if a.mime.starts_with("image/")
        || ["png", "jpg", "jpeg", "webp", "gif", "bmp"].contains(&e.as_str())
    {
        "image"
    } else if a.mime.starts_with("text/")
        || [
            "txt", "md", "csv", "json", "xml", "log", "yml", "yaml", "ini", "conf", "pem", "pub",
        ]
        .contains(&e.as_str())
    {
        "text"
    } else {
        "other"
    }
}

impl Preview {
    pub fn load(ctx: &egui::Context, name: &str, bytes: &[u8]) -> Result<Preview, String> {
        if let Ok(picture) = image::load_from_memory(bytes) {
            let picture = if picture.width().max(picture.height()) > 2400 {
                picture.thumbnail(2400, 2400)
            } else {
                picture
            };
            let rgba = picture.to_rgba8();
            let size = [rgba.width() as usize, rgba.height() as usize];
            let pixels = egui::ColorImage::from_rgba_unmultiplied(size, rgba.as_raw());
            return Ok(Preview::Picture(ctx.load_texture(
                name,
                pixels,
                egui::TextureOptions::LINEAR,
            )));
        }
        match std::str::from_utf8(bytes) {
            Ok(t) if bytes.len() <= 1024 * 1024 => {
                Ok(Preview::Text(Zeroizing::new(t.to_string())))
            }
            _ => Err("This file cannot be shown here. You can still save a copy.".into()),
        }
    }

    pub fn show(&self, ui: &mut Ui, room: Vec2) {
        match self {
            Preview::Picture(t) => {
                let size = t.size_vec2();
                let scale = (room.x / size.x).min(room.y / size.y).min(1.0);
                ui.vertical_centered(|ui| ui.image((t.id(), size * scale)));
            }
            Preview::Text(t) => {
                egui::ScrollArea::both()
                    .max_height(room.y)
                    .auto_shrink([false, false])
                    .show(ui, |ui| {
                        ui.add(
                            egui::Label::new(
                                RichText::new(t.as_str())
                                    .font(theme::mono(13.0))
                                    .color(colour::ink()),
                            )
                            .extend(),
                        );
                    });
            }
        }
    }
}

impl App {
    pub fn files_section(&mut self, ui: &mut Ui, v: &Unlocked, n: &Note) {
        if !n.attachments.is_empty() {
            theme::section_label(
                ui,
                &if n.attachments.len() == 1 {
                    "1 FILE".to_string()
                } else {
                    format!("{} FILES", n.attachments.len())
                },
            );
        }
        for a in &n.attachments {
            let stored = Ref::of(a);
            let here = stored.as_ref().is_none_or(|r| v.files.has(r));
            let mut detail = files::readable(files::size(a));
            if let Some(r) = stored.as_ref().filter(|_| !here) {
                let got = v.files.received(r) * 100 / r.chunks();
                detail += &if got > 0 {
                    format!(" · receiving, {got}%")
                } else {
                    " · on your other device, waiting to sync".to_string()
                };
            }
            theme::inset(ui, |ui| {
                ui.horizontal(|ui| {
                    theme::badge(ui, if here { "document" } else { "all" }, "attach", 36.0);
                    ui.vertical(|ui| {
                        let buttons = match (here, kind(a)) {
                            (true, "other") => 235.0,
                            (true, _) => 295.0,
                            _ => 170.0,
                        };
                        ui.set_width((ui.available_width() - buttons).max(90.0));
                        ui.spacing_mut().item_spacing.y = 1.0;
                        ui.add(
                            egui::Label::new(
                                RichText::new(&a.name)
                                    .font(theme::sans(15.0))
                                    .color(colour::ink()),
                            )
                            .truncate(),
                        );
                        theme::muted(ui, &detail);
                    });
                    ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                        ui.spacing_mut().button_padding.x = 9.0;
                        ui.spacing_mut().item_spacing.x = 3.0;
                        if theme::quiet(ui, "Remove", colour::red()).clicked() {
                            self.modal = Some(Modal::Confirm {
                                title: "Remove file?".into(),
                                message: format!(
                                    "“{}” will be removed from this item here and on your paired devices.",
                                    a.name
                                ),
                                confirm: "Remove".into(),
                                action: Action::RemoveAttachment(n.id.clone(), a.id.clone()),
                            });
                        }
                        if theme::quiet(ui, "Rename", colour::green()).clicked() {
                            self.modal = Some(Modal::Text {
                                title: "Rename file".into(),
                                hint: "File name".into(),
                                value: a.name.clone(),
                                error: String::new(),
                                action: TextAction::RenameFile(n.id.clone(), a.id.clone()),
                            });
                        }
                        if here {
                            if theme::quiet(ui, "Save", colour::green())
                                .on_hover_text("Save a readable copy")
                                .clicked()
                            {
                                self.verify(
                                    "Save a readable copy",
                                    crate::app::AfterVerify::ExportAttachment(
                                        n.id.clone(),
                                        a.id.clone(),
                                    ),
                                );
                            }
                            if kind(a) != "other"
                                && theme::quiet(ui, "View", colour::green()).clicked()
                            {
                                self.deferred
                                    .push(Deferred::Preview(n.id.clone(), a.id.clone()));
                            }
                        }
                    });
                });
            });
        }
        ui.add_space(4.0);
        ui.horizontal(|ui| {
            if theme::small(ui, "Add files").clicked() {
                self.deferred.push(Deferred::PickFiles(n.id.clone()));
            }
            theme::muted(ui, "or drop them on this window. Up to 16 GB each.");
        });
    }
}
