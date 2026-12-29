//! Record menus contain labels only. Resolve the record at activation time.
use super::*;

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum RowAction {
    Open,
    Edit,
    User,
    Pass,
    Code,
    NoteText,
    Pin,
    Trash,
    Restore,
}
use RowAction::*;

fn choices(n: &Note, notes: bool) -> Vec<(RowAction, &'static str)> {
    if n.trashed_at != 0 {
        return vec![(Restore, "Restore item")];
    }
    let mut list = Vec::new();
    if n.kind == "login" || n.kind == "authenticator" {
        if !n.field("username").is_empty() {
            list.push((User, "Copy username"));
        }
        if !n.field("password").is_empty() {
            list.push((Pass, "Copy password"));
        }
        if !n.field("totp").is_empty() && Totp::parse(n.field("totp")).is_ok() {
            list.push((Code, "Copy login code"));
        }
    }
    if n.kind == "note" {
        list.push((NoteText, "Copy note"));
    }
    if !notes {
        list.push((Open, "View details"));
    }
    list.push((Edit, if notes { "Open note" } else { "Edit item" }));
    list.push((
        Pin,
        match (notes, n.pinned) {
            (true, true) => "Unpin note",
            (true, false) => "Pin note",
            (_, true) => "Remove from favourites",
            _ => "Add to favourites",
        },
    ));
    list.push((Trash, "Move to Trash"));
    list
}
fn icon(ui: &Ui, r: egui::Rect, a: RowAction) {
    let c = r.left_center() + egui::vec2(19., 0.);
    let p = ui.painter();
    let st = egui::Stroke::new(
        1.5,
        if a == Trash {
            colour::red()
        } else {
            colour::green()
        },
    );
    let pt = |x, y| c + egui::vec2(x, y);
    let line = |a, b| {
        p.line_segment([a, b], st);
    };
    let rect = |x, y, w, h| {
        p.rect_stroke(
            egui::Rect::from_min_size(pt(x, y), egui::vec2(w, h)),
            2.,
            st,
            egui::StrokeKind::Inside,
        );
    };
    match a {
        Trash => {
            rect(-5., -4., 10., 11.);
            line(pt(-7., -5.), pt(7., -5.));
            line(pt(-2., -7.), pt(2., -7.));
        }
        Code => {
            p.circle_stroke(c, 7., st);
            line(c, pt(0., -4.));
            line(c, pt(3., 2.));
        }
        User => {
            p.circle_stroke(pt(0., -4.), 3., st);
            rect(-6., 1., 12., 6.);
        }
        Pass => {
            p.circle_stroke(pt(-4., 0.), 3.5, st);
            line(c, pt(8., 0.));
            line(pt(6., 0.), pt(6., 4.));
        }
        Edit => {
            line(pt(-5., 4.), pt(5., -6.));
            line(pt(-3., 6.), pt(7., -4.));
            line(pt(5., -6.), pt(7., -4.));
            line(pt(-6., 6.), pt(-5., 4.));
        }
        Pin => {
            let mut points = Vec::new();
            for i in 0..=10 {
                let t = i as f32 * std::f32::consts::PI / 5.;
                let d = if i % 2 == 0 { 8. } else { 4. };
                points.push(pt(t.sin() * d, -t.cos() * d));
            }
            p.add(egui::Shape::line(points, st));
        }
        _ => {
            rect(-6., -7., 12., 14.);
            line(pt(-3., -2.), pt(3., -2.));
            line(pt(-3., 2.), pt(2., 2.));
        }
    }
}
impl App {
    pub fn record_menu(&mut self, r: &egui::Response, n: &Note, notes: bool) {
        let mut popup = egui::Popup::context_menu(r).id(egui::Id::unique(("record-menu", &n.id)));
        if r.contains_pointer() && r.ctx.input(|i| i.pointer.secondary_clicked()) {
            popup = popup.open_memory(egui::SetOpenCommand::Bool(true));
        }
        let key = egui::Id::unique(("record-menu", &n.id));
        if r.has_focus()
            && r.ctx
                .input_mut(|i| i.consume_key(egui::Modifiers::SHIFT, egui::Key::F10))
        {
            egui::Popup::open_id(&r.ctx, key);
        }
        if egui::Popup::is_id_open(&r.ctx, key)
            && egui::Popup::position_of_id(&r.ctx, key).is_none()
        {
            popup = popup.at_position(r.rect.center());
        }
        popup
            .frame(
                egui::Frame::popup(&r.ctx.global_style())
                    .fill(colour::surface())
                    .stroke(egui::Stroke::new(1., colour::line()))
                    .corner_radius(14)
                    .inner_margin(7),
            )
            .width(244.)
            .show(|ui| {
                ui.set_width(244.);
                ui.spacing_mut().item_spacing.y = 2.;
                ui.add_space(4.);
                ui.horizontal(|ui| {
                    ui.add_space(8.);
                    ui.add(
                        egui::Label::new(
                            RichText::new(n.display_title())
                                .font(theme::bold(14.))
                                .color(colour::green()),
                        )
                        .truncate(),
                    );
                });
                ui.add_space(3.);
                ui.separator();
                let mut copying = false;
                for (a, label) in choices(n, notes) {
                    let copy = matches!(a, User | Pass | Code | NoteText);
                    if a == Trash || copying && !copy {
                        ui.separator();
                    }
                    copying = copy;
                    let (rect, row) =
                        ui.allocate_exact_size(egui::vec2(244., 34.), egui::Sense::click());
                    row.widget_info(|| egui::WidgetInfo::labeled(egui::Role::Button, true, label));
                    let row = row.on_hover_cursor(egui::CursorIcon::PointingHand);
                    if row.hovered() || row.has_focus() {
                        ui.painter().rect_filled(
                            rect,
                            8.,
                            if a == Trash {
                                colour::danger_fill()
                            } else {
                                colour::selected()
                            },
                        );
                    }
                    ui.painter().text(
                        rect.left_center() + egui::vec2(38., 0.),
                        egui::Align2::LEFT_CENTER,
                        label,
                        theme::sans(15.),
                        if a == Trash {
                            colour::red()
                        } else {
                            colour::ink()
                        },
                    );
                    icon(ui, row.rect, a);
                    if row.clicked() {
                        self.deferred.push(Deferred::Row(n.id.clone(), a));
                        ui.close();
                    }
                }
            });
    }
    pub fn row_action(&mut self, id: String, a: RowAction) {
        if self.modal.is_some() {
            return;
        }
        if self.expired() || crate::platform::session_locked() {
            self.lock();
            return;
        }
        let notes = self.page == Page::Notes;
        let shared = self.shared.clone();
        let mut g = shared.lock().unwrap();
        let Some(v) = g.as_mut() else { return };
        let Some(n) = v.find(&id) else { return };
        if !choices(n, notes).iter().any(|(k, _)| *k == a) {
            return;
        }
        let active = self.note.as_ref().is_some_and(|d| d.id == id);
        if v.busy.contains(&id) && !active {
            self.toast("Finish editing this item first.");
            return;
        }
        match a {
            User => self.copy_secret(n.field("username")),
            Pass => self.copy_secret(n.field("password")),
            Code => self.copy_code(n.field("totp")),
            NoteText => {
                let value = Zeroizing::new(if active {
                    let d = self.note.as_ref().unwrap();
                    if d.body.is_empty() {
                        d.title.clone()
                    } else {
                        d.body.clone()
                    }
                } else {
                    if n.body.is_empty() {
                        n.title.clone()
                    } else {
                        n.body.clone()
                    }
                });
                self.copy_secret(&value);
            }
            Open | Edit => {
                drop(g);
                if !active {
                    self.navigate(if notes {
                        Nav::Note(Some(id))
                    } else if a == Open {
                        Nav::Pane(Pane::Detail(id))
                    } else {
                        Nav::Pane(Pane::Edit(id))
                    });
                }
            }
            Pin | Restore => {
                let mut c = n.clone();
                if a == Restore {
                    c.trashed_at = 0;
                } else {
                    c.pinned = !c.pinned;
                }
                c.modified = note::now_ms();
                if self.store(v, c) && a == Restore {
                    self.toast("Item restored");
                }
            }
            Trash => {
                self.modal = Some(Modal::Confirm {
                    title: "Move to Trash?".into(),
                    message: format!(
                        "You can restore “{}” from Vault → Trash.",
                        n.display_title()
                    ),
                    confirm: "Move to Trash".into(),
                    action: if active {
                        Action::TrashNote(id)
                    } else {
                        Action::TrashRecord(id, n.modified)
                    },
                })
            }
        }
    }
}
