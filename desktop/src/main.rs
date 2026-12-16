#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod app;
mod audio;
mod config;
mod db;
mod library;
mod limiter;
mod logging;
mod loudness;
mod lyrics;
mod model;
mod stats;
mod stretch;
mod ui;

use eframe::egui;

fn main() -> eframe::Result<()> {
    let (mut cfg, cfg_error) = config::Config::load();
    let (applied_installer, installer_error) = config::apply_installer_settings(&mut cfg);
    if applied_installer {
        let _ = cfg.save();
    }
    let _ = config::ensure_dirs();
    logging::init(config::data_dir().join("logs"), cfg.logging);
    if let Some(error) = cfg_error.as_ref().or(installer_error.as_ref()) {
        logging::report("config", error, "");
    }

    let options = eframe::NativeOptions {
        viewport: egui::ViewportBuilder::default()
            .with_inner_size([1280.0, 820.0])
            .with_min_inner_size([760.0, 540.0])
            .with_resizable(true)
            .with_title("Klyd")
            .with_app_id("klyd.desktop"),
        renderer: eframe::Renderer::Glow,
        persist_window: true,
        persistence_path: Some(config::data_dir().join("window")),
        centered: true,
        ..Default::default()
    };

    let startup_warning = cfg_error.or(installer_error);
    eframe::run_native(
        "Klyd",
        options,
        Box::new(move |cc| {
            let app = app::KlydApp::new(cc, cfg, startup_warning);
            Ok(Box::new(app))
        }),
    )
}
