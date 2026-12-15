use eframe::egui;
use super::icons::{self, Icon};
use super::theme::{self, Palette};
use egui::{
    pos2, vec2, Align, Color32, CornerRadius, Rect, Response, RichText, Sense, Stroke,
    StrokeKind, TextureHandle, Ui,
};

pub fn icon_button(ui: &mut Ui, icon: Icon, size: f32, color: Color32, filled: bool) -> Response {
    let (rect, response) = ui.allocate_exact_size(vec2(size, size), Sense::click());
    if response.hovered() {
        ui.painter()
            .circle_filled(rect.center(), size * 0.46, ui.visuals().widgets.hovered.bg_fill);
    }
    let icon_rect = Rect::from_center_size(rect.center(), vec2(size * 0.58, size * 0.58));
    icons::paint(
        ui.painter(),
        icon_rect,
        icon,
        if response.hovered() {
            ui.visuals().strong_text_color()
        } else {
            color
        },
        filled,
    );
    response
}

pub fn accent_icon_button(
    ui: &mut Ui,
    icon: Icon,
    size: f32,
    color: Color32,
    filled: bool,
    palette: Palette,
) -> Response {
    let (rect, response) = ui.allocate_exact_size(vec2(size, size), Sense::click());
    if response.hovered() {
        ui.painter()
            .circle_filled(rect.center(), size * 0.46, palette.hover);
    }
    let icon_rect = Rect::from_center_size(rect.center(), vec2(size * 0.58, size * 0.58));
    icons::paint(
        ui.painter(),
        icon_rect,
        icon,
        if response.hovered() { palette.text } else { color },
        filled,
    );
    response
}

pub fn play_button(ui: &mut Ui, playing: bool, size: f32, palette: Palette) -> Response {
    let (rect, response) = ui.allocate_exact_size(vec2(size, size), Sense::click());
    let center = rect.center();
    let radius = size * 0.5;
    let fill = if response.hovered() {
        palette.text.gamma_multiply(0.92)
    } else {
        palette.text
    };
    ui.painter().circle_filled(center, radius, fill);
    let icon_rect = Rect::from_center_size(center, vec2(size * 0.46, size * 0.46));
    icons::paint(
        ui.painter(),
        icon_rect,
        if playing { Icon::Pause } else { Icon::Play },
        palette.on_accent,
        true,
    );
    response
}

pub fn chip(ui: &mut Ui, text: &str, selected: bool, enabled: bool, palette: Palette) -> Response {
    let color = if !enabled {
        palette.faint
    } else if selected {
        palette.on_accent
    } else {
        palette.text
    };
    let galley = ui
        .painter()
        .layout_no_wrap(text.to_string(), theme::regular(13.0), color);
    let size = galley.size() + vec2(22.0, 9.0);
    let (rect, response) = ui.allocate_exact_size(size, Sense::click());
    let fill = if selected {
        palette.text
    } else if response.hovered() && enabled {
        palette.hover
    } else {
        palette.elevated
    };
    ui.painter()
        .rect_filled(rect, CornerRadius::same((size.y * 0.5) as u8), fill);
    if !selected {
        ui.painter().rect_stroke(
            rect,
            CornerRadius::same((size.y * 0.5) as u8),
            Stroke::new(1.0, palette.border),
            StrokeKind::Inside,
        );
    }
    let text_pos = rect.center() - galley.size() * 0.5;
    ui.painter().galley(text_pos, galley, color);
    response
}

pub fn section_label(ui: &mut Ui, text: &str, palette: Palette) {
    ui.add_space(4.0);
    ui.label(
        RichText::new(text)
            .font(theme::semibold(12.0))
            .color(palette.muted),
    );
}

pub fn divider(ui: &mut Ui, palette: Palette) {
    let width = ui.available_width();
    let (rect, _) = ui.allocate_exact_size(vec2(width, 1.0), Sense::hover());
    ui.painter()
        .rect_filled(rect, 0, palette.border.gamma_multiply(0.7));
}

pub fn cover(
    ui: &mut Ui,
    texture: Option<&TextureHandle>,
    size: f32,
    radius: f32,
    palette: Palette,
) -> Response {
    let (rect, response) = ui.allocate_exact_size(vec2(size, size), Sense::hover());
    if let Some(texture) = texture {
        let image = egui::Image::from_texture(egui::load::SizedTexture::new(
            texture.id(),
            vec2(size, size),
        ))
        .corner_radius(CornerRadius::same(radius as u8))
        .fit_to_exact_size(vec2(size, size));
        ui.put(rect, image);
    } else {
        ui.painter().rect_filled(
            rect,
            CornerRadius::same(radius as u8),
            palette.elevated,
        );
        let icon_rect = Rect::from_center_size(rect.center(), vec2(size * 0.34, size * 0.34));
        icons::paint(ui.painter(), icon_rect, Icon::Note, palette.faint, false);
    }
    response
}

pub fn empty_state(ui: &mut Ui, icon: Icon, title: &str, text: &str, palette: Palette) {
    ui.vertical_centered(|ui| {
        ui.add_space(ui.available_height() * 0.22);
        let (rect, _) = ui.allocate_exact_size(vec2(56.0, 56.0), Sense::hover());
        icons::paint(
            ui.painter(),
            Rect::from_center_size(rect.center(), vec2(30.0, 30.0)),
            icon,
            palette.faint,
            false,
        );
        ui.add_space(10.0);
        ui.label(RichText::new(title).font(theme::semibold(18.0)).color(palette.text));
        ui.add_space(4.0);
        ui.label(RichText::new(text).font(theme::regular(13.0)).color(palette.muted));
    });
}

pub fn progress(
    ui: &mut Ui,
    position_ms: u64,
    duration_ms: u64,
    palette: Palette,
) -> Option<u64> {
    let desired = vec2(ui.available_width(), 18.0);
    let (rect, response) = ui.allocate_exact_size(desired, Sense::click_and_drag());
    let line = Rect::from_center_size(rect.center(), vec2(rect.width(), 3.0));
    let fraction = if duration_ms > 0 {
        (position_ms as f32 / duration_ms as f32).clamp(0.0, 1.0)
    } else {
        0.0
    };
    ui.painter()
        .rect_filled(line, CornerRadius::same(2), palette.border);
    let filled = Rect::from_min_max(
        line.left_top(),
        pos2(line.left() + line.width() * fraction, line.bottom()),
    );
    ui.painter()
        .rect_filled(filled, CornerRadius::same(2), palette.text);
    if response.hovered() || response.dragged() {
        let x = line.left() + line.width() * fraction;
        ui.painter()
            .circle_filled(pos2(x, line.center().y), 5.0, palette.text);
    }
    let mut seek = None;
    if response.dragged() || response.clicked() {
        if let Some(pos) = response.interact_pointer_pos() {
            let frac = ((pos.x - line.left()) / line.width().max(1.0)).clamp(0.0, 1.0);
            seek = Some((frac * duration_ms as f32) as u64);
        }
    }
    seek
}

pub fn card<R>(
    ui: &mut Ui,
    palette: Palette,
    add_contents: impl FnOnce(&mut Ui) -> R,
) -> R {
    egui::Frame::new()
        .fill(palette.elevated)
        .stroke(Stroke::new(1.0, palette.border))
        .corner_radius(12)
        .inner_margin(egui::Margin::symmetric(14, 12))
        .show(ui, add_contents)
        .inner
}

pub fn centered_icon_label(
    ui: &mut Ui,
    icon: Icon,
    title: &str,
    subtitle: &str,
    palette: Palette,
) {
    ui.horizontal(|ui| {
        let (rect, _) = ui.allocate_exact_size(vec2(26.0, 26.0), Sense::hover());
        icons::paint(
            ui.painter(),
            Rect::from_center_size(rect.center(), vec2(16.0, 16.0)),
            icon,
            palette.muted,
            false,
        );
        ui.vertical(|ui| {
            ui.label(RichText::new(title).font(theme::regular(13.0)).color(palette.text));
            if !subtitle.is_empty() {
                ui.label(
                    RichText::new(subtitle)
                        .font(theme::regular(11.0))
                        .color(palette.muted),
                );
            }
        });
    });
}

pub fn key_value(ui: &mut Ui, key: &str, value: &str, palette: Palette) {
    ui.horizontal(|ui| {
        ui.label(RichText::new(key).font(theme::regular(12.5)).color(palette.muted));
        ui.with_layout(egui::Layout::right_to_left(Align::Center), |ui| {
            ui.label(RichText::new(value).font(theme::semibold(12.5)).color(palette.text));
        });
    });
}
