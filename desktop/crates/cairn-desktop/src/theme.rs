//! The phone's visual language on the desktop: warm paper, green accent, serif headings, rounded
//! white cards. Colours and proportions come from `MainActivity` and `AppNavigation`.

use eframe::egui::{
    self, Color32, CornerRadius, FontData, FontDefinitions, FontFamily, FontId, Margin, Pos2, Rect,
    Response, RichText, Sense, Stroke, TextEdit, Ui, Vec2,
};
use std::sync::Arc;

/// The colours in use, light or dark. The phone's `Palette` has the same values.
pub mod colour {
    use eframe::egui::Color32;
    use std::sync::atomic::{AtomicBool, Ordering};

    static DARK: AtomicBool = AtomicBool::new(false);

    pub fn set_dark(on: bool) {
        DARK.store(on, Ordering::Relaxed);
    }
    pub fn dark() -> bool {
        DARK.load(Ordering::Relaxed)
    }
    fn pick(light: u32, night: u32) -> Color32 {
        let c = if dark() { night } else { light };
        Color32::from_rgb((c >> 16) as u8, (c >> 8) as u8, c as u8)
    }

    /// The page behind everything.
    pub fn paper() -> Color32 {
        pick(0xf5f3ec, 0x121714)
    }
    pub fn ink() -> Color32 {
        pick(0x222b25, 0xe9eee8)
    }
    /// Accent for text, icons and focus.
    pub fn green() -> Color32 {
        pick(0x245c43, 0x8fd1ae)
    }
    pub fn muted() -> Color32 {
        pick(0x626860, 0xa5b0a7)
    }
    pub fn line() -> Color32 {
        pick(0xdcded2, 0x2f3933)
    }
    /// Cards, panels and dialogs.
    pub fn surface() -> Color32 {
        pick(0xfffef9, 0x1c2420)
    }
    pub fn red() -> Color32 {
        pick(0x963c32, 0xf0a397)
    }
    pub fn amber() -> Color32 {
        pick(0x85500c, 0xe7c07a)
    }
    pub fn selected() -> Color32 {
        pick(0xdcecdf, 0x25392e)
    }
    /// Filled buttons and the text on them.
    pub fn fill() -> Color32 {
        pick(0x245c43, 0x2f7354)
    }
    pub fn on_fill() -> Color32 {
        Color32::from_rgb(0xff, 0xfe, 0xf9)
    }
    pub fn field() -> Color32 {
        pick(0xfffef9, 0x202924)
    }
    pub fn danger_fill() -> Color32 {
        pick(0xfaeee9, 0x3d2622)
    }

    /// Background and foreground of an item type's tile.
    pub fn tile(kind: &str) -> (Color32, Color32) {
        let (a, b, c, d) = match kind {
            "folder" => (0xf6ecd4, 0x855920, 0x3a3020, 0xe5c48a),
            "card" => (0xe2edf6, 0x275574, 0x1e2f3c, 0x9ccbec),
            "identity" => (0xefe7f5, 0x68458a, 0x30263b, 0xcfb3ea),
            "document" => (0xf7e8dc, 0x914721, 0x3b2a1f, 0xecb491),
            "note" => (0xdbefec, 0x16645b, 0x1b3431, 0x8bd3c9),
            "custom" => (0xe8eaf3, 0x485182, 0x272a3d, 0xb4bcee),
            "favourites" => (0xf9edcf, 0x85500c, 0x3b3019, 0xeac877),
            "authenticator" => (0xdff0e2, 0x1d6a3f, 0x1c3526, 0x8edba8),
            "trash" => (0xf8e5df, 0x963c32, 0x3d2622, 0xf0a397),
            _ => (0xe3eee4, 0x225840, 0x20332a, 0x8fd1ae),
        };
        (pick(a, c), pick(b, d))
    }
}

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

    restyle(ctx);
}

/// Applies the chosen appearance. `None` follows the system. Returns whether anything changed.
pub fn appearance(ctx: &egui::Context, dark: Option<bool>) -> bool {
    let dark = dark.unwrap_or_else(|| ctx.system_theme() == Some(egui::Theme::Dark));
    if dark == colour::dark() {
        return false;
    }
    colour::set_dark(dark);
    restyle(ctx);
    ctx.request_repaint();
    true
}

fn restyle(ctx: &egui::Context) {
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
        v.dark_mode = colour::dark();
        v.override_text_color = Some(colour::ink());
        v.panel_fill = colour::paper();
        v.window_fill = colour::surface();
        v.window_stroke = Stroke::new(1.0, colour::line());
        v.window_corner_radius = CornerRadius::same(16);
        v.window_shadow = egui::Shadow {
            offset: [0, 6],
            blur: 24,
            spread: 0,
            color: Color32::from_black_alpha(if colour::dark() { 130 } else { 40 }),
        };
        v.popup_shadow = v.window_shadow;
        v.extreme_bg_color = colour::field();
        v.text_edit_bg_color = Some(colour::field());
        v.faint_bg_color = colour::paper();
        v.hyperlink_color = colour::green();
        v.selection.bg_fill = colour::selected();
        v.selection.stroke = Stroke::new(1.0, colour::green());
        v.text_cursor.stroke = Stroke::new(2.0, colour::green());
        // A steady cursor lets the window sleep completely between key presses.
        v.text_cursor.blink = false;
        for w in [
            &mut v.widgets.inactive,
            &mut v.widgets.hovered,
            &mut v.widgets.active,
            &mut v.widgets.open,
        ] {
            w.corner_radius = CornerRadius::same(12);
            w.weak_bg_fill = colour::paper();
            // Checkboxes and slider rails need to stand out from the page behind them.
            w.bg_fill = colour::selected();
            w.bg_stroke = Stroke::new(1.0, colour::muted().gamma_multiply(0.6));
            w.fg_stroke = Stroke::new(1.5, colour::green());
            w.expansion = 0.0;
        }
        v.widgets.hovered.bg_stroke = Stroke::new(1.0, colour::green());
        v.widgets.active.bg_stroke = Stroke::new(1.5, colour::green());
        v.widgets.noninteractive.bg_stroke = Stroke::new(1.0, colour::line());
        v.widgets.noninteractive.fg_stroke = Stroke::new(1.0, colour::ink());
        v.widgets.noninteractive.bg_fill = colour::surface();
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
    ui.label(RichText::new(text).font(serif(size)).color(colour::ink()));
}

pub fn text(ui: &mut Ui, text: &str, size: f32, colour: Color32) -> Response {
    ui.label(RichText::new(text).font(sans(size)).color(colour))
}

pub fn strong(ui: &mut Ui, text: &str, size: f32, colour: Color32) -> Response {
    ui.label(RichText::new(text).font(bold(size)).color(colour))
}

pub fn muted(ui: &mut Ui, s: &str) -> Response {
    text(ui, s, 13.0, colour::muted())
}

fn styled(label: &str, primary: bool, size: f32, height: f32) -> egui::Button<'static> {
    egui::Button::new(
        RichText::new(label.to_string())
            .font(bold(size))
            .color(if primary {
                colour::on_fill()
            } else {
                colour::green()
            }),
    )
    .fill(if primary {
        colour::fill()
    } else {
        colour::paper()
    })
    .stroke(if primary {
        Stroke::NONE
    } else {
        Stroke::new(1.0, colour::line())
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
        egui::Button::new(RichText::new(label).font(bold(14.0)).color(colour::red()))
            .fill(colour::danger_fill())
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
        .fill(colour::field())
        .stroke(Stroke::new(1.0, colour::line()))
        .corner_radius(CornerRadius::same(12))
        .inner_margin(Margin::symmetric(14, 11))
}

/// Single-line input. Password inputs are masked and refuse copy and cut, like the phone.
pub fn input(ui: &mut Ui, value: &mut String, hint: &str, password: bool, max: usize) -> Response {
    let w = ui.available_width();
    let edit = TextEdit::singleline(value)
        .hint_text(RichText::new(hint).color(colour::muted()))
        .password(password)
        .font(sans(16.0))
        .text_color(colour::ink())
        .char_limit(max)
        .frame(field_frame())
        .desired_width(w);
    ui.add(edit)
}

pub fn multiline(ui: &mut Ui, value: &mut String, hint: &str, rows: usize, max: usize) -> Response {
    let w = ui.available_width();
    ui.add(
        TextEdit::multiline(value)
            .hint_text(RichText::new(hint).color(colour::muted()))
            .font(sans(16.0))
            .text_color(colour::ink())
            .char_limit(max)
            .desired_rows(rows)
            .frame(field_frame())
            .desired_width(w),
    )
}

/// Clickable white card with the phone's 14 dp corners.
pub fn card(ui: &mut Ui, selected: bool, add: impl FnOnce(&mut Ui)) -> Response {
    let frame = egui::Frame::new()
        .fill(if selected {
            colour::selected()
        } else {
            colour::surface()
        })
        .stroke(Stroke::new(
            1.0,
            if selected {
                colour::green()
            } else {
                colour::line()
            },
        ))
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
            Stroke::new(1.0, colour::green()),
            egui::StrokeKind::Inside,
        );
    }
    ui.add_space(4.0);
    r.on_hover_cursor(egui::CursorIcon::PointingHand)
}

/// A clickable list row. Buttons inside it keep their own clicks.
pub fn row(
    ui: &mut Ui,
    salt: impl std::hash::Hash + std::fmt::Debug,
    selected: bool,
    add: impl FnOnce(&mut Ui),
) -> Response {
    let background = ui.painter().add(egui::Shape::Noop);
    let r = ui
        .scope_builder(
            egui::UiBuilder::new().id_salt(salt).sense(Sense::click()),
            |ui| {
                egui::Frame::new()
                    .inner_margin(Margin::symmetric(13, 11))
                    .show(ui, |ui| {
                        ui.set_width(ui.available_width());
                        add(ui);
                    });
            },
        )
        .response;
    let active = selected || r.hovered() || r.has_focus();
    ui.painter().set(
        background,
        egui::epaint::RectShape::new(
            r.rect,
            CornerRadius::same(14),
            if selected {
                colour::selected()
            } else {
                colour::surface()
            },
            Stroke::new(
                if r.has_focus() { 2.0 } else { 1.0 },
                if active {
                    colour::green()
                } else {
                    colour::line()
                },
            ),
            egui::StrokeKind::Inside,
        ),
    );
    r.on_hover_cursor(egui::CursorIcon::PointingHand)
}

/// A bordered group on an item's page.
pub fn inset(ui: &mut Ui, add: impl FnOnce(&mut Ui)) {
    egui::Frame::new()
        .fill(colour::paper())
        .stroke(Stroke::new(1.0, colour::line()))
        .corner_radius(CornerRadius::same(14))
        .inner_margin(Margin::symmetric(15, 10))
        .show(ui, |ui| {
            ui.set_width(ui.available_width());
            add(ui);
        });
    ui.add_space(1.0);
}

/// A small status pill with a symbol. The label may be empty in tight spaces.
pub fn chip(ui: &mut Ui, symbol: &str, label: &str, tint: Color32) -> Response {
    let font = bold(13.0);
    let galley = ui.painter().layout_no_wrap(label.to_string(), font, tint);
    let width = if label.is_empty() {
        34.0
    } else {
        galley.size().x + 44.0
    };
    let (r, response) = ui.allocate_exact_size(Vec2::new(width, 34.0), Sense::click());
    let edge = if response.hovered() || response.has_focus() {
        tint
    } else {
        colour::line()
    };
    ui.painter().rect(
        r,
        17.0,
        colour::surface(),
        Stroke::new(1.0, edge),
        egui::StrokeKind::Inside,
    );
    glyph(
        ui.painter(),
        r.left_center() + Vec2::new(17.0, 0.0),
        symbol,
        tint,
    );
    ui.painter().galley(
        r.left_center() + Vec2::new(31.0, -galley.size().y / 2.0),
        galley,
        tint,
    );
    response.on_hover_cursor(egui::CursorIcon::PointingHand)
}

/// A text-only button for secondary actions inside a row.
pub fn quiet(ui: &mut Ui, label: &str, colour: Color32) -> Response {
    ui.add(
        egui::Button::new(RichText::new(label).font(bold(13.5)).color(colour))
            .fill(Color32::TRANSPARENT)
            .stroke(Stroke::NONE)
            .min_size(Vec2::new(0.0, 32.0)),
    )
}

pub fn progress(ui: &mut Ui, share: f32) {
    let (r, _) = ui.allocate_exact_size(Vec2::new(ui.available_width(), 7.0), Sense::hover());
    ui.painter().rect_filled(r, 3.5, colour::line());
    let filled = Rect::from_min_size(r.min, Vec2::new(r.width() * share.clamp(0.0, 1.0), 7.0));
    ui.painter().rect_filled(filled, 3.5, colour::green());
}

/// Time left for a login code: a ring that empties and warms in colour for the last seconds.
pub fn ring(ui: &mut Ui, left: u64, period: u64, size: f32) {
    let (rect, _) = ui.allocate_exact_size(Vec2::splat(size), Sense::hover());
    let tint = match left {
        0..=5 => colour::red(),
        6..=10 => colour::amber(),
        _ => colour::green(),
    };
    let (centre, radius) = (rect.center(), size * 0.42);
    let painter = ui.painter();
    painter.circle_stroke(centre, radius, Stroke::new(size * 0.09, colour::line()));
    let share = left as f32 / period.max(1) as f32;
    let steps = 40;
    let points = (0..=steps)
        .map(|i| {
            let angle = std::f32::consts::TAU * share * i as f32 / steps as f32
                - std::f32::consts::FRAC_PI_2;
            centre + Vec2::angled(angle) * radius
        })
        .collect();
    painter.add(egui::Shape::line(points, Stroke::new(size * 0.09, tint)));
    painter.text(
        centre,
        egui::Align2::CENTER_CENTER,
        left.to_string(),
        bold(size * 0.36),
        tint,
    );
}

/// Small line symbols for what an item holds.
pub fn glyph(painter: &egui::Painter, c: Pos2, name: &str, tint: Color32) {
    let s = Stroke::new(1.5, tint);
    let p = |x: f32, y: f32| c + Vec2::new(x, y);
    let path = |points: &[(f32, f32)]| {
        painter.add(egui::Shape::line(
            points.iter().map(|(x, y)| p(*x, *y)).collect(),
            s,
        ));
    };
    match name {
        "code" => {
            painter.circle_stroke(c, 7.0, s);
            path(&[(0., -3.6), (0., 0.), (2.8, 1.8)]);
        }
        "attach" => path(&[
            (5.5, -1.5),
            (-0.5, 4.5),
            (-3.2, 5.0),
            (-5.2, 3.0),
            (-4.8, 0.2),
            (1.4, -5.8),
            (3.6, -6.2),
            (5.0, -4.6),
            (4.6, -2.6),
            (-1.2, 3.0),
            (-2.6, 2.4),
            (-2.4, 1.0),
            (2.2, -3.4),
        ]),
        "star" => {
            let points = (0..10)
                .map(|k| {
                    let angle = (k as f32 * 0.2 - 0.5) * std::f32::consts::PI;
                    c + Vec2::angled(angle) * if k % 2 == 0 { 7.5 } else { 3.4 }
                })
                .collect();
            painter.add(egui::Shape::closed_line(points, s));
        }
        "wifi" => {
            for r in [3.5f32, 7.0, 10.5] {
                let points = (0..=12)
                    .map(|i| {
                        let a = -std::f32::consts::FRAC_PI_2 - 0.75 + 1.5 * i as f32 / 12.0;
                        p(0.0, 5.0) + Vec2::angled(a) * r
                    })
                    .collect();
                painter.add(egui::Shape::line(points, s));
            }
            painter.circle_filled(p(0.0, 5.0), 1.3, tint);
        }
        "usb" => {
            path(&[(0., 8.), (0., -7.)]);
            path(&[(-2.2, -4.8), (0., -7.5), (2.2, -4.8)]);
            path(&[(0., 4.), (-4.5, 1.), (-4.5, -1.5)]);
            path(&[(0., 2.), (4.5, -0.8), (4.5, -3.)]);
            painter.circle_filled(p(-4.5, -2.), 1.6, tint);
            painter.circle_filled(p(4.5, -3.8), 1.6, tint);
        }
        "bluetooth" => path(&[
            (-4., -4.),
            (4., 4.),
            (0., 8.),
            (0., -8.),
            (4., -4.),
            (-4., 4.),
        ]),
        "check" => path(&[(-6., 0.5), (-2., 4.5), (6., -4.5)]),
        "alert" => {
            painter.add(egui::Shape::closed_line(
                vec![p(0., -7.), p(7.5, 6.), p(-7.5, 6.)],
                s,
            ));
            path(&[(0., -2.4), (0., 1.6)]);
            painter.circle_filled(p(0., 3.8), 0.9, tint);
        }
        "device" => {
            painter.rect_stroke(
                Rect::from_min_max(p(-8., -6.), p(4., 4.)),
                2.0,
                s,
                egui::StrokeKind::Middle,
            );
            painter.rect_stroke(
                Rect::from_min_max(p(3., -2.), p(8., 7.)),
                1.5,
                s,
                egui::StrokeKind::Middle,
            );
        }
        // Two arrows chasing each other.
        "sync" => {
            for turn in [0.0, std::f32::consts::PI] {
                let points: Vec<Pos2> = (0..=10)
                    .map(|i| c + Vec2::angled(turn + 0.35 + 2.2 * i as f32 / 10.0) * 6.8)
                    .collect();
                let end = points[10];
                painter.add(egui::Shape::line(points, s));
                let a = turn + 2.55;
                for side in [a - 0.4, a - 2.6] {
                    painter.line_segment([end, end + Vec2::angled(side) * 3.8], s);
                }
            }
        }
        _ => {}
    }
}

/// A coloured tile with a symbol.
pub fn badge(ui: &mut Ui, tone: &str, symbol: &str, size: f32) {
    let (fill, tint) = colour::tile(tone);
    let (r, _) = ui.allocate_exact_size(Vec2::splat(size), Sense::hover());
    ui.painter().rect_filled(r, size * 0.32, fill);
    glyph(ui.painter(), r.center(), symbol, tint);
}

/// Logins and codes show their initial in a colour of their own, so a long list scans quickly.
pub fn avatar(ui: &mut Ui, kind: &str, name: &str, size: f32) {
    let initial = name
        .chars()
        .find(|c| c.is_alphanumeric())
        .filter(|_| matches!(kind, "login" | "authenticator"));
    let (r, _) = ui.allocate_exact_size(Vec2::splat(size), Sense::hover());
    match initial {
        Some(c) => {
            // Java's String.hashCode, so an item has the same colour on the phone.
            let hash = name
                .to_lowercase()
                .encode_utf16()
                .fold(0i32, |h, u| h.wrapping_mul(31).wrapping_add(u as i32));
            let kinds = [
                "login",
                "card",
                "identity",
                "document",
                "note",
                "custom",
                "favourites",
            ];
            let (fill, tint) = colour::tile(kinds[hash.rem_euclid(7) as usize]);
            ui.painter().rect_filled(r, size * 0.32, fill);
            ui.painter().text(
                r.center(),
                egui::Align2::CENTER_CENTER,
                c.to_uppercase().to_string(),
                bold(size * 0.46),
                tint,
            );
        }
        None => {
            ui.painter()
                .rect_filled(r, size * 0.32, colour::tile(kind).0);
            section_icon(ui.painter(), r.center(), kind);
        }
    }
}

/// Four bars and a word: a rough guide to how hard a password is to guess.
pub fn strength(ui: &mut Ui, password: &str) {
    if password.is_empty() {
        return;
    }
    let level = cairn_core::tools::strength(password);
    let tint = match level {
        0 | 1 => colour::red(),
        2 => colour::amber(),
        _ => colour::green(),
    };
    ui.horizontal(|ui| {
        let width = ((ui.available_width() - 110.0) / 4.0).clamp(24.0, 90.0);
        for i in 1..=4 {
            let (r, _) = ui.allocate_exact_size(Vec2::new(width, 4.0), Sense::hover());
            ui.painter()
                .rect_filled(r, 2.0, if i <= level { tint } else { colour::line() });
        }
        text(ui, cairn_core::tools::STRENGTH[level], 13.0, tint);
    });
}

pub fn panel_frame() -> egui::Frame {
    egui::Frame::new()
        .fill(colour::surface())
        .stroke(Stroke::new(1.0, colour::line()))
        .corner_radius(CornerRadius::same(16))
        .inner_margin(Margin::same(22))
}

pub fn section_label(ui: &mut Ui, label: &str) {
    ui.add_space(14.0);
    strong(ui, label, 12.0, colour::green());
    ui.add_space(2.0);
}

pub fn line(ui: &mut Ui) {
    let w = ui.available_width();
    let (r, _) = ui.allocate_exact_size(Vec2::new(w, 1.0), Sense::hover());
    ui.painter().rect_filled(r, 0.0, colour::line());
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
                strong(ui, title, 16.0, colour::ink());
                if !description.is_empty() {
                    text(ui, description, 14.0, colour::muted());
                }
                ui.add_space(8.0);
            });
            ui.label(RichText::new("›").font(sans(24.0)).color(colour::muted()));
        },
    );
    let rect = Rect::from_min_max(top, Pos2::new(top.x + w, inner.response.rect.max.y));
    let r = ui.interact(rect, ui.scope_id().with(("row", title)), Sense::click());
    if r.hovered() {
        ui.painter()
            .rect_filled(rect, 8.0, colour::selected().gamma_multiply(0.45));
    }
    line(ui);
    r.on_hover_cursor(egui::CursorIcon::PointingHand)
}

/// The cairn mark: three stacked stones on a green tile.
pub fn mark(painter: &egui::Painter, rect: Rect) {
    let u = rect.width() / 34.0;
    let at = |x: f32, y: f32| Pos2::new(rect.min.x + x * u, rect.min.y + y * u);
    painter.rect_filled(rect, 10.0 * u, colour::green());
    painter.rect_filled(
        Rect::from_min_max(at(7.0, 23.0), at(27.0, 27.0)),
        2.0 * u,
        colour::paper(),
    );
    painter.rect_filled(
        Rect::from_min_max(at(10.0, 16.0), at(24.0, 21.0)),
        2.5 * u,
        colour::paper(),
    );
    painter.add(egui::Shape::ellipse_filled(
        at(17.5, 10.5),
        Vec2::new(3.5 * u, 3.5 * u),
        colour::paper(),
    ));
}

pub fn brand(ui: &mut Ui, caption: &str) {
    ui.horizontal(|ui| {
        let (r, _) = ui.allocate_exact_size(Vec2::splat(34.0), Sense::hover());
        mark(ui.painter(), r);
        ui.add_space(6.0);
        ui.label(
            RichText::new("cairn")
                .font(serif(25.0))
                .color(colour::ink()),
        );
        ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
            text(ui, caption, 12.0, colour::muted());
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
    let colour = colour::tile(section).1;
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
        "authenticator" => {
            painter.circle_stroke(center, 7.5, stroke);
            line(pt(0., -4.), center);
            line(center, pt(3., 2.));
        }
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
            // The icon keeps the launcher colours in either appearance.
            let c = if stone {
                Color32::from_rgb(0xf5, 0xf3, 0xec)
            } else {
                Color32::from_rgb(0x24, 0x5c, 0x43)
            };
            rgba[i..i + 4].copy_from_slice(&[c.r(), c.g(), c.b(), 255]);
        }
    }
    egui::IconData {
        rgba,
        width: n as u32,
        height: n as u32,
    }
}
