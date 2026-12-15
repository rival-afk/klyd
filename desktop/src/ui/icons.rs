use eframe::egui;
use egui::{pos2, vec2, Color32, Painter, Pos2, Rect, Shape, Stroke, StrokeKind};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Icon {
    Play,
    Pause,
    Next,
    Prev,
    Heart,
    HeartFilled,
    HeartOff,
    Queue,
    Lyrics,
    Stats,
    Settings,
    Search,
    Folder,
    Note,
    Volume,
    VolumeMute,
    Repeat,
    RepeatOne,
    Shuffle,
    Close,
    More,
    Download,
    Upload,
    Sun,
    Moon,
    Eq,
    Trash,
    Plus,
    ChevronDown,
    ChevronUp,
    ChevronRight,
    Check,
    Warning,
    Home,
    List,
    Refresh,
    External,
    Clock,
    User,
}

pub fn paint(painter: &Painter, rect: Rect, icon: Icon, color: Color32, filled: bool) {
    let w = rect.width().min(rect.height());
    let stroke = Stroke::new((w * 0.085).clamp(1.3, 2.4), color);
    let r = Rect::from_center_size(rect.center(), vec2(w, w));
    let p = |x: f32, y: f32| pos2(r.left() + w * x, r.top() + w * y);
    let line = |a: Pos2, b: Pos2| painter.line_segment([a, b], stroke);
    let tri = |pts: [Pos2; 3]| {
        painter.add(Shape::convex_polygon(
            pts.to_vec(),
            color,
            Stroke::NONE,
        ));
    };

    match icon {
        Icon::Play => tri([p(0.34, 0.20), p(0.34, 0.80), p(0.80, 0.50)]),
        Icon::Pause => {
            let radius = w * 0.025;
            painter.rect_filled(
                Rect::from_min_max(p(0.31, 0.21), p(0.44, 0.79)),
                radius,
                color,
            );
            painter.rect_filled(
                Rect::from_min_max(p(0.56, 0.21), p(0.69, 0.79)),
                radius,
                color,
            );
        }
        Icon::Next => {
            tri([p(0.62, 0.20), p(0.62, 0.80), p(0.20, 0.50)]);
            painter.rect_filled(
                Rect::from_min_max(p(0.68, 0.21), p(0.78, 0.79)),
                w * 0.02,
                color,
            );
        }
        Icon::Prev => {
            tri([p(0.38, 0.20), p(0.38, 0.80), p(0.80, 0.50)]);
            painter.rect_filled(
                Rect::from_min_max(p(0.22, 0.21), p(0.32, 0.79)),
                w * 0.02,
                color,
            );
        }
        Icon::Heart | Icon::HeartFilled | Icon::HeartOff => {
            paint_heart(painter, r, color, filled || icon == Icon::HeartFilled);
            if icon == Icon::HeartOff {
                painter.line_segment([p(0.18, 0.18), p(0.82, 0.82)], stroke);
            }
        }
        Icon::Queue | Icon::List => {
            for (i, y) in [0.28f32, 0.50, 0.72].iter().enumerate() {
                line(p(0.20, *y), p(if i == 0 { 0.74 } else { 0.80 }, *y));
            }
            if icon == Icon::Queue {
                tri([p(0.58, 0.40), p(0.58, 0.60), p(0.74, 0.50)]);
            }
        }
        Icon::Lyrics => {
            painter.rect_stroke(
                Rect::from_min_max(p(0.16, 0.20), p(0.84, 0.68)),
                w * 0.12,
                stroke,
                StrokeKind::Inside,
            );
            line(p(0.32, 0.36), p(0.68, 0.36));
            line(p(0.32, 0.50), p(0.60, 0.50));
            painter.add(Shape::line(
                vec![p(0.40, 0.68), p(0.40, 0.82), p(0.55, 0.68)],
                stroke,
            ));
        }
        Icon::Stats => {
            for (x, top) in [(0.24f32, 0.58f32), (0.44, 0.38), (0.64, 0.48)] {
                painter.rect_filled(
                    Rect::from_min_max(p(x, top), p(x + 0.12, 0.78)),
                    w * 0.025,
                    color,
                );
            }
            line(p(0.18, 0.82), p(0.82, 0.82));
        }
        Icon::Settings => {
            painter.circle_stroke(r.center(), w * 0.22, stroke);
            painter.circle_stroke(r.center(), w * 0.075, stroke);
            for i in 0..8 {
                let a = i as f32 / 8.0 * std::f32::consts::TAU;
                let inner = pos2(
                    r.center().x + a.cos() * w * 0.30,
                    r.center().y + a.sin() * w * 0.30,
                );
                let outer = pos2(
                    r.center().x + a.cos() * w * 0.40,
                    r.center().y + a.sin() * w * 0.40,
                );
                line(inner, outer);
            }
        }
        Icon::Search => {
            painter.circle_stroke(p(0.44, 0.44), w * 0.24, stroke);
            line(p(0.62, 0.62), p(0.82, 0.82));
        }
        Icon::Folder => {
            let pts = vec![
                p(0.16, 0.32),
                p(0.38, 0.32),
                p(0.45, 0.24),
                p(0.82, 0.24),
                p(0.82, 0.74),
                p(0.16, 0.74),
            ];
            painter.add(Shape::closed_line(pts, stroke));
            line(p(0.16, 0.40), p(0.82, 0.40));
        }
        Icon::Note => {
            painter.circle_filled(p(0.32, 0.72), w * 0.10, color);
            line(p(0.42, 0.72), p(0.42, 0.24));
            line(p(0.42, 0.24), p(0.72, 0.18));
            line(p(0.72, 0.18), p(0.72, 0.56));
            painter.circle_filled(p(0.64, 0.58), w * 0.085, color);
        }
        Icon::Volume | Icon::VolumeMute => {
            painter.add(Shape::convex_polygon(
                vec![p(0.18, 0.42), p(0.30, 0.42), p(0.46, 0.26), p(0.46, 0.74), p(0.30, 0.58), p(0.18, 0.58)],
                color,
                Stroke::NONE,
            ));
            if icon == Icon::Volume {
                for radius in [0.12f32, 0.22] {
                    let pts = arc_points(r.center() + vec2(w * 0.02, 0.0), w * radius, -0.8, 0.8, 10);
                    painter.add(Shape::line(pts, stroke));
                }
            } else {
                line(p(0.60, 0.38), p(0.80, 0.62));
                line(p(0.80, 0.38), p(0.60, 0.62));
            }
        }
        Icon::Repeat | Icon::RepeatOne => {
            let top = 0.30;
            let bottom = 0.70;
            line(p(0.22, top), p(0.76, top));
            line(p(0.76, top), p(0.76, bottom));
            line(p(0.24, bottom), p(0.78, bottom));
            line(p(0.24, bottom), p(0.24, top));
            tri([p(0.68, 0.24), p(0.82, 0.30), p(0.68, 0.36)]);
            tri([p(0.32, 0.64), p(0.18, 0.70), p(0.32, 0.76)]);
            if icon == Icon::RepeatOne {
                painter.text(
                    r.center(),
                    egui::Align2::CENTER_CENTER,
                    "1",
                    egui::FontId::new(w * 0.26, egui::FontFamily::Proportional),
                    color,
                );
            }
        }
        Icon::Shuffle => {
            line(p(0.18, 0.30), p(0.34, 0.30));
            line(p(0.34, 0.30), p(0.66, 0.70));
            line(p(0.66, 0.70), p(0.80, 0.70));
            line(p(0.18, 0.70), p(0.34, 0.70));
            line(p(0.34, 0.70), p(0.66, 0.30));
            line(p(0.66, 0.30), p(0.80, 0.30));
            tri([p(0.70, 0.24), p(0.82, 0.30), p(0.70, 0.36)]);
            tri([p(0.70, 0.64), p(0.82, 0.70), p(0.70, 0.76)]);
        }
        Icon::Close => {
            line(p(0.26, 0.26), p(0.74, 0.74));
            line(p(0.74, 0.26), p(0.26, 0.74));
        }
        Icon::More => {
            for x in [0.28f32, 0.50, 0.72] {
                painter.circle_filled(p(x, 0.50), w * 0.055, color);
            }
        }
        Icon::Download | Icon::Upload => {
            let down = icon == Icon::Download;
            line(p(0.50, if down { 0.22 } else { 0.58 }), p(0.50, if down { 0.58 } else { 0.22 }));
            if down {
                line(p(0.50, 0.58), p(0.36, 0.44));
                line(p(0.50, 0.58), p(0.64, 0.44));
            } else {
                line(p(0.50, 0.22), p(0.36, 0.36));
                line(p(0.50, 0.22), p(0.64, 0.36));
            }
            painter.add(Shape::line(
                vec![p(0.22, 0.72), p(0.22, 0.80), p(0.78, 0.80), p(0.78, 0.72)],
                stroke,
            ));
        }
        Icon::Sun => {
            painter.circle_stroke(r.center(), w * 0.18, stroke);
            for i in 0..8 {
                let a = i as f32 / 8.0 * std::f32::consts::TAU;
                let inner = pos2(
                    r.center().x + a.cos() * w * 0.28,
                    r.center().y + a.sin() * w * 0.28,
                );
                let outer = pos2(
                    r.center().x + a.cos() * w * 0.40,
                    r.center().y + a.sin() * w * 0.40,
                );
                line(inner, outer);
            }
        }
        Icon::Moon => {
            let pts = arc_points(r.center(), w * 0.34, 0.55, 5.7, 24);
            painter.add(Shape::line(pts, stroke));
        }
        Icon::Eq => {
            for (x, y) in [(0.30f32, 0.38f32), (0.50, 0.60), (0.70, 0.30)] {
                line(p(x, 0.22), p(x, 0.78));
                painter.circle_filled(p(x, y), w * 0.07, color);
            }
        }
        Icon::Trash => {
            line(p(0.22, 0.30), p(0.78, 0.30));
            line(p(0.38, 0.30), p(0.38, 0.20));
            line(p(0.62, 0.30), p(0.62, 0.20));
            line(p(0.38, 0.20), p(0.62, 0.20));
            painter.add(Shape::line(
                vec![p(0.28, 0.34), p(0.32, 0.80), p(0.68, 0.80), p(0.72, 0.34)],
                stroke,
            ));
        }
        Icon::Plus => {
            line(p(0.50, 0.22), p(0.50, 0.78));
            line(p(0.22, 0.50), p(0.78, 0.50));
        }
        Icon::ChevronDown => {
            line(p(0.28, 0.40), p(0.50, 0.62));
            line(p(0.50, 0.62), p(0.72, 0.40));
        }
        Icon::ChevronUp => {
            line(p(0.28, 0.60), p(0.50, 0.38));
            line(p(0.50, 0.38), p(0.72, 0.60));
        }
        Icon::ChevronRight => {
            line(p(0.40, 0.28), p(0.62, 0.50));
            line(p(0.62, 0.50), p(0.40, 0.72));
        }
        Icon::Check => {
            line(p(0.24, 0.52), p(0.44, 0.72));
            line(p(0.44, 0.72), p(0.78, 0.30));
        }
        Icon::Warning => {
            painter.add(Shape::closed_line(
                vec![p(0.50, 0.20), p(0.84, 0.80), p(0.16, 0.80)],
                stroke,
            ));
            line(p(0.50, 0.40), p(0.50, 0.60));
            painter.circle_filled(p(0.50, 0.70), w * 0.035, color);
        }
        Icon::Home => {
            painter.add(Shape::line(
                vec![p(0.16, 0.48), p(0.50, 0.20), p(0.84, 0.48)],
                stroke,
            ));
            painter.add(Shape::line(
                vec![p(0.26, 0.44), p(0.26, 0.80), p(0.74, 0.80), p(0.74, 0.44)],
                stroke,
            ));
        }
        Icon::Refresh => {
            let pts = arc_points(r.center(), w * 0.30, -1.2, 4.2, 20);
            painter.add(Shape::line(pts, stroke));
            line(p(0.70, 0.20), p(0.72, 0.38));
            line(p(0.72, 0.38), p(0.54, 0.34));
        }
        Icon::External => {
            painter.rect_stroke(
                Rect::from_min_max(p(0.20, 0.34), p(0.66, 0.80)),
                w * 0.04,
                stroke,
                StrokeKind::Inside,
            );
            line(p(0.46, 0.54), p(0.82, 0.18));
            line(p(0.62, 0.18), p(0.82, 0.18));
            line(p(0.82, 0.18), p(0.82, 0.38));
        }
        Icon::Clock => {
            painter.circle_stroke(r.center(), w * 0.30, stroke);
            line(r.center(), p(0.50, 0.28));
            line(r.center(), p(0.68, 0.55));
        }
        Icon::User => {
            painter.circle_stroke(p(0.50, 0.34), w * 0.16, stroke);
            painter.add(Shape::line(
                vec![p(0.20, 0.82), p(0.28, 0.62), p(0.72, 0.62), p(0.80, 0.82)],
                stroke,
            ));
        }
    }
}

fn paint_heart(painter: &Painter, r: Rect, color: Color32, filled: bool) {
    let w = r.width();
    let cx = r.center().x;
    let cy = r.center().y;
    if filled {
        let radius = w * 0.235;
        painter.circle_filled(pos2(cx - w * 0.205, cy - w * 0.10), radius, color);
        painter.circle_filled(pos2(cx + w * 0.205, cy - w * 0.10), radius, color);
        painter.add(Shape::convex_polygon(
            vec![
                pos2(cx - w * 0.44, cy - w * 0.03),
                pos2(cx + w * 0.44, cy - w * 0.03),
                pos2(cx, cy + w * 0.47),
            ],
            color,
            Stroke::NONE,
        ));
    } else {
        let pts = heart_points(r, 64);
        painter.add(Shape::closed_line(
            pts,
            Stroke::new((w * 0.085).clamp(1.3, 2.4), color),
        ));
    }
}

fn heart_points(r: Rect, n: usize) -> Vec<Pos2> {
    let w = r.width();
    let cx = r.center().x;
    let cy = r.center().y;
    let mut points = Vec::with_capacity(n + 1);
    for i in 0..=n {
        let t = i as f32 / n as f32 * std::f32::consts::TAU;
        let x = 16.0 * t.sin().powi(3);
        let y = -(13.0 * t.cos() - 5.0 * (2.0 * t).cos() - 2.0 * (3.0 * t).cos()
            - (4.0 * t).cos());
        points.push(pos2(
            cx + x / 34.0 * w * 0.94,
            cy + y / 34.0 * w * 0.94 + w * 0.04,
        ));
    }
    points
}

fn arc_points(center: Pos2, radius: f32, start: f32, end: f32, n: usize) -> Vec<Pos2> {
    let mut points = Vec::with_capacity(n + 1);
    for i in 0..=n {
        let t = start + (end - start) * i as f32 / n as f32;
        points.push(pos2(
            center.x + radius * t.cos(),
            center.y + radius * t.sin(),
        ));
    }
    points
}
