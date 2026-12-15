use eframe::egui;
use egui::{
    Color32, FontData, FontDefinitions, FontFamily, FontId, Stroke, TextStyle, Vec2,
};
use std::sync::Arc;

pub const SEMIBOLD: &str = "semibold";
pub const REGULAR: &str = "noto";

pub fn install(ctx: &egui::Context) {
    let mut fonts = FontDefinitions::default();
    fonts.font_data.insert(
        REGULAR.to_string(),
        Arc::new(FontData::from_static(include_bytes!(
            "../../assets/fonts/NotoSans-Regular.ttf"
        ))),
    );
    fonts.font_data.insert(
        SEMIBOLD.to_string(),
        Arc::new(FontData::from_static(include_bytes!(
            "../../assets/fonts/NotoSans-SemiBold.ttf"
        ))),
    );
    fonts
        .families
        .entry(FontFamily::Proportional)
        .or_default()
        .insert(0, REGULAR.to_string());
    fonts
        .families
        .entry(FontFamily::Monospace)
        .or_default()
        .push(REGULAR.to_string());
    fonts.families.insert(
        FontFamily::Name(SEMIBOLD.into()),
        vec![SEMIBOLD.to_string(), REGULAR.to_string()],
    );
    ctx.set_fonts(fonts);
}

#[derive(Clone, Copy, Debug)]
pub struct Palette {
    pub dark: bool,
    pub bg: Color32,
    pub panel: Color32,
    pub elevated: Color32,
    pub hover: Color32,
    pub border: Color32,
    pub text: Color32,
    pub muted: Color32,
    pub faint: Color32,
    pub accent: Color32,
    pub on_accent: Color32,
    pub danger: Color32,
}

pub fn palette(dark: bool) -> Palette {
    if dark {
        Palette {
            dark,
            bg: Color32::from_rgb(10, 10, 11),
            panel: Color32::from_rgb(16, 16, 18),
            elevated: Color32::from_rgb(23, 23, 26),
            hover: Color32::from_rgb(32, 32, 36),
            border: Color32::from_rgb(40, 40, 45),
            text: Color32::from_rgb(243, 243, 245),
            muted: Color32::from_rgb(151, 151, 159),
            faint: Color32::from_rgb(99, 99, 107),
            accent: Color32::from_rgb(255, 255, 255),
            on_accent: Color32::from_rgb(12, 12, 13),
            danger: Color32::from_rgb(230, 124, 124),
        }
    } else {
        Palette {
            dark,
            bg: Color32::from_rgb(246, 246, 247),
            panel: Color32::from_rgb(255, 255, 255),
            elevated: Color32::from_rgb(247, 247, 248),
            hover: Color32::from_rgb(236, 236, 239),
            border: Color32::from_rgb(220, 220, 225),
            text: Color32::from_rgb(20, 20, 22),
            muted: Color32::from_rgb(104, 104, 112),
            faint: Color32::from_rgb(150, 150, 158),
            accent: Color32::from_rgb(18, 18, 20),
            on_accent: Color32::from_rgb(255, 255, 255),
            danger: Color32::from_rgb(186, 60, 60),
        }
    }
}

pub fn apply(ctx: &egui::Context, dark: bool) {
    let p = palette(dark);
    let mut visuals = if dark {
        egui::Visuals::dark()
    } else {
        egui::Visuals::light()
    };
    visuals.panel_fill = p.panel;
    visuals.window_fill = p.panel;
    visuals.extreme_bg_color = p.bg;
    visuals.faint_bg_color = p.elevated;
    visuals.override_text_color = Some(p.text);
    visuals.widgets.noninteractive.bg_fill = p.panel;
    visuals.widgets.noninteractive.bg_stroke = Stroke::new(1.0, p.border);
    visuals.widgets.noninteractive.fg_stroke = Stroke::new(1.0, p.text);
    visuals.widgets.inactive.bg_fill = p.elevated;
    visuals.widgets.inactive.weak_bg_fill = p.elevated;
    visuals.widgets.inactive.bg_stroke = Stroke::new(1.0, p.border);
    visuals.widgets.inactive.fg_stroke = Stroke::new(1.0, p.muted);
    visuals.widgets.hovered.bg_fill = p.hover;
    visuals.widgets.hovered.weak_bg_fill = p.hover;
    visuals.widgets.hovered.bg_stroke = Stroke::new(1.0, p.border);
    visuals.widgets.hovered.fg_stroke = Stroke::new(1.0, p.text);
    visuals.widgets.active.bg_fill = p.hover;
    visuals.widgets.active.weak_bg_fill = p.hover;
    visuals.widgets.active.bg_stroke = Stroke::new(1.0, p.text);
    visuals.widgets.active.fg_stroke = Stroke::new(1.0, p.text);
    visuals.selection.bg_fill = p.text.gamma_multiply(if dark { 0.20 } else { 0.12 });
    visuals.selection.stroke = Stroke::new(1.0, p.text);
    visuals.window_stroke = Stroke::new(1.0, p.border);
    visuals.window_corner_radius = 14.into();
    visuals.menu_corner_radius = 10.into();

    ctx.set_visuals_of(egui::Theme::Dark, visuals.clone());
    ctx.set_visuals_of(egui::Theme::Light, visuals);
    ctx.all_styles_mut(|style| {
    style.spacing.item_spacing = Vec2::new(10.0, 8.0);
    style.spacing.button_padding = Vec2::new(12.0, 7.0);
    style.spacing.slider_width = 130.0;
    style.spacing.interact_size.y = 30.0;
    style.spacing.scroll.bar_width = 6.0;
    style.spacing.scroll.floating = false;
    style.text_styles = [
        (
            TextStyle::Heading,
            FontId::new(27.0, FontFamily::Name(SEMIBOLD.into())),
        ),
        (
            TextStyle::Body,
            FontId::new(14.5, FontFamily::Proportional),
        ),
        (
            TextStyle::Button,
            FontId::new(14.0, FontFamily::Proportional),
        ),
        (
            TextStyle::Small,
            FontId::new(12.0, FontFamily::Proportional),
        ),
        (
            TextStyle::Monospace,
            FontId::new(13.0, FontFamily::Monospace),
        ),
    ]
    .into();
    });
}

pub fn semibold(size: f32) -> FontId {
    FontId::new(size, FontFamily::Name(SEMIBOLD.into()))
}

pub fn regular(size: f32) -> FontId {
    FontId::new(size, FontFamily::Proportional)
}
