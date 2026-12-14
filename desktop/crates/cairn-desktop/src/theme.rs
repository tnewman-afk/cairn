//! The phone's visual language on the desktop: warm paper, green accent, serif headings, rounded
//! white cards. Colours and proportions come from `MainActivity` and `AppNavigation`.

use eframe::egui::{
    self, Color32, CornerRadius, FontData, FontDefinitions, FontFamily, FontId, Margin, Pos2, Rect,
    Response, RichText, Sense, Stroke, TextEdit, Ui, Vec2,
};
use std::sync::Arc;

pub const PAPER: Color32 = Color32::from_rgb(0xf5, 0xf3, 0xec);
pub const INK: Color32 = Color32::from_rgb(0x22, 0x2b, 0x25);
pub const GREEN: Color32 = Color32::from_rgb(0x24, 0x5c, 0x43);
pub const MUTED: Color32 = Color32::from_rgb(0x68, 0x6e, 0x65);
pub const LINE: Color32 = Color32::from_rgb(0xdc, 0xde, 0xd2);
pub const WHITE: Color32 = Color32::from_rgb(0xff, 0xfe, 0xf9);
pub const RED: Color32 = Color32::from_rgb(0x96, 0x3c, 0x32);
pub const SELECTED: Color32 = Color32::from_rgb(0xe2, 0xec, 0xdf);

const SERIF: &str = "serif";
const BOLD: &str = "bold";

pub fn install(ctx: &egui::Context) {
    let mut fonts = FontDefinitions::default();
    let mut add = |name: &str, bytes: &'static [u8]| {
        fonts
            .font_data
            .insert(name.into(), Arc::new(FontData::from_static(bytes)));
    };
    add(
        "roboto",
        include_bytes!("../assets/fonts/roboto-latin-400-normal.ttf"),
    );
    add(
        "roboto-ext",
        include_bytes!("../assets/fonts/roboto-latin-ext-400-normal.ttf"),
    );
    add(
        "roboto-bold",
        include_bytes!("../assets/fonts/roboto-latin-700-normal.ttf"),
    );
    add(
        "roboto-bold-ext",
        include_bytes!("../assets/fonts/roboto-latin-ext-700-normal.ttf"),
    );
    add(
        "noto-serif",
        include_bytes!("../assets/fonts/noto-serif-latin-400-normal.ttf"),
    );
    add(
        "noto-serif-ext",
        include_bytes!("../assets/fonts/noto-serif-latin-ext-400-normal.ttf"),
    );
    add(
        "roboto-mono",
        include_bytes!("../assets/fonts/roboto-mono-latin-400-normal.ttf"),
    );
    // egui's bundled fonts stay as fallbacks for symbols; system fonts cover other scripts.
    let fallback: Vec<String> = fonts.families[&FontFamily::Proportional].clone();
    let family = |first: &[&str]| -> Vec<String> {
        first
            .iter()
            .map(|s| s.to_string())
            .chain(fallback.iter().cloned())
            .collect()
    };
    fonts
        .families
        .insert(FontFamily::Proportional, family(&["roboto", "roboto-ext"]));
    fonts.families.insert(
        FontFamily::Name(BOLD.into()),
        family(&["roboto-bold", "roboto-bold-ext"]),
    );
    fonts.families.insert(
        FontFamily::Name(SERIF.into()),
        family(&["noto-serif", "noto-serif-ext", "roboto"]),
    );
    let mut mono = vec!["roboto-mono".to_string()];
    mono.extend(fonts.families[&FontFamily::Monospace].iter().cloned());
    fonts.families.insert(FontFamily::Monospace, mono);
    ctx.set_fonts(fonts);

    ctx.global_style_mut(|style| {
        style.text_styles.insert(egui::TextStyle::Body, sans(15.0));
        style
            .text_styles
            .insert(egui::TextStyle::Button, bold(14.0));
        style.text_styles.insert(egui::TextStyle::Small, sans(12.0));
        style
            .text_styles
            .insert(egui::TextStyle::Heading, serif(28.0));
        style
            .text_styles
            .insert(egui::TextStyle::Monospace, FontId::monospace(15.0));
        style.spacing.item_spacing = Vec2::new(8.0, 8.0);
        style.spacing.button_padding = Vec2::new(16.0, 8.0);
        // Only dedicated TextEdit controls should ever supply a selection for copying.
        style.interaction.selectable_labels = false;
        style.spacing.interact_size.y = 36.0;
        style.spacing.scroll.bar_width = 6.0;
        style.spacing.scroll.floating = true;
        let v = &mut style.visuals;
        v.dark_mode = false;
        v.override_text_color = Some(INK);
        v.panel_fill = PAPER;
        v.window_fill = WHITE;
        v.window_stroke = Stroke::new(1.0, LINE);
        v.window_corner_radius = CornerRadius::same(16);
        v.window_shadow = egui::Shadow {
            offset: [0, 6],
            blur: 24,
            spread: 0,
            color: Color32::from_black_alpha(40),
        };
        v.popup_shadow = v.window_shadow;
        v.extreme_bg_color = WHITE;
        v.text_edit_bg_color = Some(WHITE);
        v.faint_bg_color = PAPER;
        v.hyperlink_color = GREEN;
        v.selection.bg_fill = SELECTED;
        v.selection.stroke = Stroke::new(1.0, GREEN);
        v.text_cursor.stroke = Stroke::new(2.0, GREEN);
        // A steady cursor lets the window sleep completely between key presses.
        v.text_cursor.blink = false;
        for w in [
            &mut v.widgets.inactive,
            &mut v.widgets.hovered,
            &mut v.widgets.active,
            &mut v.widgets.open,
        ] {
            w.corner_radius = CornerRadius::same(12);
            w.weak_bg_fill = PAPER;
            w.bg_fill = WHITE;
            w.bg_stroke = Stroke::new(1.0, LINE);
            w.fg_stroke = Stroke::new(1.5, GREEN);
            w.expansion = 0.0;
        }
        v.widgets.hovered.bg_stroke = Stroke::new(1.0, GREEN);
        v.widgets.active.bg_stroke = Stroke::new(1.5, GREEN);
        v.widgets.noninteractive.bg_stroke = Stroke::new(1.0, LINE);
        v.widgets.noninteractive.fg_stroke = Stroke::new(1.0, INK);
        v.widgets.noninteractive.bg_fill = WHITE;
    });
}

pub fn sans(size: f32) -> FontId {
    FontId::proportional(size)
}
pub fn bold(size: f32) -> FontId {
    FontId::new(size, FontFamily::Name(BOLD.into()))
}
pub fn serif(size: f32) -> FontId {
    FontId::new(size, FontFamily::Name(SERIF.into()))
}
pub fn mono(size: f32) -> FontId {
    FontId::monospace(size)
}

pub fn heading(ui: &mut Ui, text: &str, size: f32) {
    ui.label(RichText::new(text).font(serif(size)).color(INK));
}

pub fn text(ui: &mut Ui, text: &str, size: f32, colour: Color32) -> Response {
    ui.label(RichText::new(text).font(sans(size)).color(colour))
}

pub fn strong(ui: &mut Ui, text: &str, size: f32, colour: Color32) -> Response {
    ui.label(RichText::new(text).font(bold(size)).color(colour))
}

pub fn muted(ui: &mut Ui, s: &str) -> Response {
    text(ui, s, 13.0, MUTED)
}

fn styled(label: &str, primary: bool, size: f32, height: f32) -> egui::Button<'static> {
    egui::Button::new(
        RichText::new(label.to_string())
            .font(bold(size))
            .color(if primary { WHITE } else { GREEN }),
    )
    .fill(if primary { GREEN } else { PAPER })
    .stroke(if primary {
        Stroke::NONE
    } else {
        Stroke::new(1.0, LINE)
    })
    .corner_radius(CornerRadius::same(14))
    .min_size(Vec2::new(0.0, height))
}

pub fn primary(ui: &mut Ui, label: &str) -> Response {
    ui.add(styled(label, true, 15.0, 46.0))
}

pub fn secondary(ui: &mut Ui, label: &str) -> Response {
    ui.add(styled(label, false, 15.0, 46.0))
}

pub fn small(ui: &mut Ui, label: &str) -> Response {
    ui.add(styled(label, false, 14.0, 36.0))
}

pub fn destructive(ui: &mut Ui, label: &str) -> Response {
    ui.add(
        egui::Button::new(RichText::new(label).font(bold(14.0)).color(RED))
            .fill(Color32::from_rgb(250, 238, 233))
            .stroke(Stroke::NONE)
            .min_size(Vec2::new(0.0, 36.0)),
    )
}

pub fn small_primary(ui: &mut Ui, label: &str) -> Response {
    ui.add(styled(label, true, 14.0, 36.0))
}

/// Full-width button, as the phone's `fullButton`.
pub fn full(ui: &mut Ui, label: &str, primary_style: bool) -> Response {
    let w = ui.available_width();
    let r = ui.add_sized([w, 46.0], styled(label, primary_style, 15.0, 46.0));
    ui.add_space(4.0);
    r
}

pub fn tab(ui: &mut Ui, label: &str, selected: bool) -> Response {
    ui.add(styled(label, selected, 14.0, 36.0))
}

fn field_frame() -> egui::Frame {
    egui::Frame::new()
        .fill(WHITE)
        .stroke(Stroke::new(1.0, LINE))
        .corner_radius(CornerRadius::same(12))
        .inner_margin(Margin::symmetric(14, 11))
}

/// Single-line input. Password inputs are masked and refuse copy and cut, like the phone.
pub fn input(ui: &mut Ui, value: &mut String, hint: &str, password: bool, max: usize) -> Response {
    let w = ui.available_width();
    let edit = TextEdit::singleline(value)
        .hint_text(RichText::new(hint).color(MUTED))
        .password(password)
        .font(sans(16.0))
        .text_color(INK)
        .char_limit(max)
        .frame(field_frame())
        .desired_width(w);
    ui.add(edit)
}

pub fn multiline(ui: &mut Ui, value: &mut String, hint: &str, rows: usize, max: usize) -> Response {
    let w = ui.available_width();
    ui.add(
        TextEdit::multiline(value)
            .hint_text(RichText::new(hint).color(MUTED))
            .font(sans(16.0))
            .text_color(INK)
            .char_limit(max)
            .desired_rows(rows)
            .frame(field_frame())
            .desired_width(w),
    )
}

/// Clickable white card with the phone's 14 dp corners.
pub fn card(ui: &mut Ui, selected: bool, add: impl FnOnce(&mut Ui)) -> Response {
    let frame = egui::Frame::new()
        .fill(if selected { SELECTED } else { WHITE })
        .stroke(Stroke::new(1.0, if selected { GREEN } else { LINE }))
        .corner_radius(CornerRadius::same(14))
        .inner_margin(Margin::same(16));
    let inner = frame.show(ui, |ui| {
        ui.set_width(ui.available_width());
        add(ui);
    });
    let r = ui.interact(
        inner.response.rect,
        inner.response.id.with("card"),
        Sense::click(),
    );
    if r.has_focus() || (r.hovered() && !selected) {
        ui.painter().rect_stroke(
            inner.response.rect,
            CornerRadius::same(14),
            Stroke::new(1.0, GREEN),
            egui::StrokeKind::Inside,
        );
    }
    ui.add_space(4.0);
    r.on_hover_cursor(egui::CursorIcon::PointingHand)
}

pub fn panel_frame() -> egui::Frame {
    egui::Frame::new()
        .fill(WHITE)
        .stroke(Stroke::new(1.0, LINE))
        .corner_radius(CornerRadius::same(16))
        .inner_margin(Margin::same(22))
}

pub fn section_label(ui: &mut Ui, label: &str) {
    ui.add_space(14.0);
    strong(ui, label, 12.0, GREEN);
    ui.add_space(2.0);
}

pub fn line(ui: &mut Ui) {
    let w = ui.available_width();
    let (r, _) = ui.allocate_exact_size(Vec2::new(w, 1.0), Sense::hover());
    ui.painter().rect_filled(r, 0.0, LINE);
}

/// The phone's settings row: bold title, muted description, chevron, divider.
pub fn action_row(ui: &mut Ui, title: &str, description: &str) -> Response {
    let w = ui.available_width();
    let top = ui.cursor().min;
    let inner = ui.allocate_ui_with_layout(
        Vec2::new(w, 0.0),
        egui::Layout::left_to_right(egui::Align::Center),
        |ui| {
            ui.set_min_height(58.0);
            ui.vertical(|ui| {
                ui.add_space(8.0);
                ui.set_width(w - 36.0);
                strong(ui, title, 16.0, INK);
                if !description.is_empty() {
                    text(ui, description, 14.0, MUTED);
                }
                ui.add_space(8.0);
            });
            ui.label(RichText::new("›").font(sans(24.0)).color(MUTED));
        },
    );
    let rect = Rect::from_min_max(top, Pos2::new(top.x + w, inner.response.rect.max.y));
    let r = ui.interact(rect, ui.scope_id().with(("row", title)), Sense::click());
    if r.hovered() {
        ui.painter()
            .rect_filled(rect, 8.0, Color32::from_black_alpha(6));
    }
    line(ui);
    r.on_hover_cursor(egui::CursorIcon::PointingHand)
}

/// The cairn mark: three stacked stones on a green tile.
pub fn mark(painter: &egui::Painter, rect: Rect) {
    let u = rect.width() / 34.0;
    let at = |x: f32, y: f32| Pos2::new(rect.min.x + x * u, rect.min.y + y * u);
    painter.rect_filled(rect, 10.0 * u, GREEN);
    painter.rect_filled(
        Rect::from_min_max(at(7.0, 23.0), at(27.0, 27.0)),
        2.0 * u,
        PAPER,
    );
    painter.rect_filled(
        Rect::from_min_max(at(10.0, 16.0), at(24.0, 21.0)),
        2.5 * u,
        PAPER,
    );
    painter.add(egui::Shape::ellipse_filled(
        at(17.5, 10.5),
        Vec2::new(3.5 * u, 3.5 * u),
        PAPER,
    ));
}

pub fn brand(ui: &mut Ui, caption: &str) {
    ui.horizontal(|ui| {
        let (r, _) = ui.allocate_exact_size(Vec2::splat(34.0), Sense::hover());
        mark(ui.painter(), r);
        ui.add_space(6.0);
        ui.label(RichText::new("cairn").font(serif(25.0)).color(INK));
        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
            text(ui, caption, 12.0, MUTED);
        });
    });
}

/// Navigation icons, drawn with the same 24-unit geometry as the phone's `AppNavigation.Icon`.
pub fn nav_icon(painter: &egui::Painter, rect: Rect, kind: usize, colour: Color32) {
    let s = rect.width() / 24.0;
    let p = |x: f32, y: f32| Pos2::new(rect.min.x + x * s, rect.min.y + y * s);
    let stroke = Stroke::new(1.7 * s.max(0.8), colour);
    match kind {
        0 => {
            painter.rect_stroke(
                Rect::from_min_max(p(4.0, 4.0), p(20.0, 20.0)),
                4.0 * s,
                stroke,
                egui::StrokeKind::Middle,
            );
            painter.circle_stroke(p(12.0, 11.0), 2.0 * s, stroke);
            painter.line_segment([p(12.0, 13.0), p(12.0, 16.0)], stroke);
        }
        1 => {
            painter.rect_stroke(
                Rect::from_min_max(p(2.0, 7.0), p(22.0, 20.0)),
                2.0 * s,
                stroke,
                egui::StrokeKind::Middle,
            );
            painter.line_segment([p(3.0, 7.0), p(3.0, 4.0)], stroke);
            painter.line_segment([p(3.0, 4.0), p(10.0, 4.0)], stroke);
            painter.line_segment([p(10.0, 4.0), p(13.0, 7.0)], stroke);
        }
        2 => {
            painter.rect_stroke(
                Rect::from_min_max(p(5.0, 3.0), p(19.0, 21.0)),
                2.0 * s,
                stroke,
                egui::StrokeKind::Middle,
            );
            for (y, x2) in [(8.0, 16.0), (12.0, 16.0), (16.0, 13.0)] {
                painter.line_segment([p(8.0, y), p(x2, y)], stroke);
            }
        }
        3 => {
            for y in [7.0, 14.0] {
                for x in [5.0, 12.0, 19.0] {
                    painter.circle_stroke(p(x, y), 1.5 * s, stroke);
                }
            }
        }
        4 => {
            let pts: Vec<Pos2> = [
                (18.0, 3.0),
                (15.0, 6.0),
                (18.0, 9.0),
                (21.0, 6.0),
                (20.5, 9.5),
                (17.5, 12.5),
                (14.0, 12.0),
                (7.0, 20.0),
                (5.0, 21.2),
                (3.0, 19.0),
                (4.0, 17.0),
                (12.0, 9.0),
                (11.6, 5.6),
                (14.5, 3.0),
            ]
            .iter()
            .map(|(x, y)| p(*x, *y))
            .collect();
            painter.add(egui::Shape::closed_line(pts, stroke));
        }
        _ => {
            painter.circle_stroke(p(12.0, 12.0), 3.0 * s, stroke);
            painter.circle_stroke(p(12.0, 12.0), 8.0 * s, stroke);
            for n in 0..8 {
                let a = n as f32 * std::f32::consts::FRAC_PI_4;
                let (sn, cs) = a.sin_cos();
                painter.line_segment(
                    [
                        p(12.0 + sn * 11.0, 12.0 - cs * 11.0),
                        p(12.0 + sn * 7.6, 12.0 - cs * 7.6),
                    ],
                    stroke,
                );
            }
        }
    }
}

/// Outline symbols shared by narrow and docked vault navigation.
pub fn section_icon(painter: &egui::Painter, center: Pos2, section: &str) {
    let colour = match section {
        "card" => Color32::from_rgb(39, 85, 116),
        "identity" => Color32::from_rgb(104, 69, 138),
        "document" => Color32::from_rgb(145, 71, 33),
        "favourites" => Color32::from_rgb(133, 80, 12),
        "trash" => RED,
        _ => GREEN,
    };
    let rect = Rect::from_center_size(center, Vec2::splat(20.0));
    let pt = |x: f32, y: f32| center + Vec2::new(x, y);
    let stroke = Stroke::new(1.55, colour);
    let line = |a, b| {
        painter.line_segment([a, b], stroke);
    };
    let outline = |a, b| {
        painter.rect_stroke(
            Rect::from_min_max(a, b),
            2,
            stroke,
            egui::StrokeKind::Middle,
        );
    };
    match section {
        "login" => nav_icon(painter, rect, 0, colour),
        "note" => nav_icon(painter, rect, 2, colour),
        "custom" => nav_icon(painter, rect, 3, colour),
        "identity" => {
            painter.circle_stroke(pt(0., -4.), 3., stroke);
            outline(pt(-6., 2.), pt(6., 7.));
        }
        "card" => {
            outline(pt(-8., -6.), pt(8., 6.));
            line(pt(-8., -2.), pt(8., -2.));
            line(pt(-5., 2.), pt(-2., 2.));
        }
        "trash" => {
            outline(pt(-5., -4.), pt(5., 7.));
            line(pt(-7., -4.), pt(7., -4.));
            line(pt(-2., -7.), pt(2., -7.));
        }
        "favourites" => {
            let points = (0..10)
                .map(|k| {
                    let angle = (k as f32 * 0.2 - 0.5) * std::f32::consts::PI;
                    center + Vec2::angled(angle) * if k % 2 == 0 { 9. } else { 4. }
                })
                .collect();
            painter.add(egui::Shape::closed_line(points, stroke));
        }
        "document" => {
            outline(pt(-6., -8.), pt(6., 8.));
            line(pt(-3., 0.), pt(3., 0.));
            line(pt(-3., 4.), pt(1., 4.));
        }
        _ => {
            for x in [-7., 2.] {
                for y in [-7., 2.] {
                    outline(pt(x, y), pt(x + 5., y + 5.));
                }
            }
        }
    }
}

/// A 64×64 RGBA window icon matching the Android launcher icon.
pub fn window_icon() -> egui::IconData {
    let n = 64usize;
    let mut rgba = vec![0u8; n * n * 4];
    let inside = |x: f32, y: f32, x0: f32, y0: f32, x1: f32, y1: f32, r: f32| {
        let cx = x.clamp(x0 + r, x1 - r);
        let cy = y.clamp(y0 + r, y1 - r);
        (x - cx).powi(2) + (y - cy).powi(2) <= r * r
    };
    let u = n as f32 / 34.0;
    for py in 0..n {
        for px in 0..n {
            let (x, y) = (px as f32 + 0.5, py as f32 + 0.5);
            let i = (py * n + px) * 4;
            if !inside(x, y, 0.0, 0.0, n as f32, n as f32, 10.0 * u) {
                continue;
            }
            let stone = inside(x, y, 7.0 * u, 23.0 * u, 27.0 * u, 27.0 * u, 2.0 * u)
                || inside(x, y, 10.0 * u, 16.0 * u, 24.0 * u, 21.0 * u, 2.5 * u)
                || (x - 17.5 * u).powi(2) + (y - 10.5 * u).powi(2) <= (3.5 * u).powi(2);
            let c = if stone { PAPER } else { GREEN };
            rgba[i..i + 4].copy_from_slice(&[c.r(), c.g(), c.b(), 255]);
        }
    }
    egui::IconData {
        rgba,
        width: n as u32,
        height: n as u32,
    }
}
