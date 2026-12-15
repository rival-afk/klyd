use chrono::{SecondsFormat, Utc};
use crossbeam_channel::{unbounded, Receiver, Sender};
use serde_json::{json, Value};
use std::collections::HashMap;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{Mutex, OnceLock};
use std::time::{Duration, Instant};

pub const ENDPOINT: &str = "https://log.rival-afk.com/ingest";
pub const PROJECT: &str = "klyd";
pub const APP_VERSION: &str = env!("CARGO_PKG_VERSION");
const MAX_PER_SESSION: usize = 25;
const DEDUPE_WINDOW: Duration = Duration::from_secs(5);

static SENDER: OnceLock<Sender<PathBuf>> = OnceLock::new();
static PENDING: OnceLock<PathBuf> = OnceLock::new();
static ENABLED: AtomicBool = AtomicBool::new(false);
static COUNT: AtomicUsize = AtomicUsize::new(0);
static DEDUPE: OnceLock<Mutex<HashMap<String, Instant>>> = OnceLock::new();
static SCREEN: OnceLock<Mutex<String>> = OnceLock::new();

pub fn init(pending_dir: PathBuf, enabled: bool) {
    ENABLED.store(enabled, Ordering::Relaxed);
    if let Err(err) = fs::create_dir_all(&pending_dir) {
        eprintln!("klyd: cannot create log dir: {err}");
        return;
    }
    let _ = PENDING.set(pending_dir.clone());
    let _ = SCREEN.set(Mutex::new("main".to_string()));
    let _ = DEDUPE.set(Mutex::new(HashMap::new()));

    let (tx, rx) = unbounded();
    let _ = SENDER.set(tx);
    let _ = std::thread::Builder::new()
        .name("klyd-log-upload".to_string())
        .spawn(move || uploader(pending_dir, rx));

    install_panic_hook();
}

pub fn set_enabled(enabled: bool) {
    ENABLED.store(enabled, Ordering::Relaxed);
}

pub fn set_screen(name: &str) {
    if let Some(screen) = SCREEN.get() {
        if let Ok(mut guard) = screen.lock() {
            guard.clear();
            guard.push_str(name);
        }
    }
}

pub fn report(kind: &str, message: &str, stack: &str) {
    if !ENABLED.load(Ordering::Relaxed) {
        return;
    }
    let _ = std::panic::catch_unwind(|| report_inner(kind, message, stack));
}

pub fn report_error(message: impl AsRef<str>, error: &dyn std::error::Error) {
    report(
        "error",
        message.as_ref(),
        &format!("{error}\n\n{}", std::backtrace::Backtrace::force_capture()),
    );
}

fn report_inner(kind: &str, message: &str, stack: &str) {
    let count = COUNT.fetch_add(1, Ordering::Relaxed) + 1;
    if count > MAX_PER_SESSION {
        return;
    }

    let signature = format!("{kind}|{}", message.chars().take(160).collect::<String>());
    if let Some(dedupe) = DEDUPE.get() {
        if let Ok(mut guard) = dedupe.lock() {
            let now = Instant::now();
            if let Some(last) = guard.get(&signature) {
                if now.duration_since(*last) < DEDUPE_WINDOW {
                    return;
                }
            }
            guard.insert(signature, now);
        }
    }

    let payload = build_payload(kind, message, stack, &[]);
    write_pending(&payload, count);
}

fn build_payload(kind: &str, message: &str, stack: &str, extras: &[(&str, String)]) -> Value {
    let screen = SCREEN
        .get()
        .and_then(|s| s.lock().ok().map(|g| g.clone()))
        .unwrap_or_default();
    let mut payload = json!({
        "type": kind,
        "level": "error",
        "project": PROJECT,
        "timestamp": Utc::now().to_rfc3339_opts(SecondsFormat::Millis, true),
        "app_version": APP_VERSION,
        "version_code": "1",
        "package": "org.rivalafk.klyd.desktop",
        "debug": cfg!(debug_assertions),
        "device": device_name(),
        "os": os_info::get().to_string(),
        "platform": std::env::consts::OS,
        "foreground_activity": screen,
        "message": message,
        "stacktrace": stack,
    });
    if let Some(map) = payload.as_object_mut() {
        for (key, value) in extras {
            map.insert((*key).to_string(), Value::String(value.clone()));
        }
    }
    payload
}

fn write_pending(payload: &Value, count: usize) {
    let Some(dir) = PENDING.get() else {
        return;
    };
    let now = Utc::now().timestamp_millis();
    let path = dir.join(format!("log-{now}-{count}.json"));
    let text = match serde_json::to_string(payload) {
        Ok(t) => t,
        Err(_) => return,
    };
    if fs::write(&path, text).is_err() {
        return;
    }
    trim_pending(dir);
    if let Some(tx) = SENDER.get() {
        let _ = tx.send(path);
    }
}

fn trim_pending(dir: &Path) {
    let Ok(entries) = fs::read_dir(dir) else {
        return;
    };
    let mut files: Vec<_> = entries
        .filter_map(Result::ok)
        .map(|e| e.path())
        .filter(|p| p.extension().is_some_and(|e| e == "json"))
        .collect();
    if files.len() <= 100 {
        return;
    }
    files.sort();
    let remove = files.len() - 100;
    for path in files.into_iter().take(remove) {
        let _ = fs::remove_file(path);
    }
}

fn uploader(pending_dir: PathBuf, rx: Receiver<PathBuf>) {
    let agent = ureq::Agent::config_builder()
        .timeout_global(Some(Duration::from_secs(8)))
        .user_agent(format!("Klyd/{APP_VERSION} (Windows)"))
        .build()
        .new_agent();

    retry_pending(&agent, &pending_dir);

    while let Ok(path) = rx.recv() {
        if !path.exists() {
            continue;
        }
        if upload(&agent, &path).is_ok() {
            let _ = fs::remove_file(path);
        }
    }
}

fn retry_pending(agent: &ureq::Agent, dir: &Path) {
    let Ok(entries) = fs::read_dir(dir) else {
        return;
    };
    let mut files: Vec<_> = entries
        .filter_map(Result::ok)
        .map(|e| e.path())
        .filter(|p| p.extension().is_some_and(|e| e == "json"))
        .collect();
    files.sort();
    for path in files.into_iter().take(50) {
        if upload(agent, &path).is_ok() {
            let _ = fs::remove_file(path);
        }
    }
}

fn upload(agent: &ureq::Agent, path: &Path) -> Result<(), ()> {
    let text = fs::read_to_string(path).map_err(|_| ())?;
    let response = agent
        .post(ENDPOINT)
        .header("Content-Type", "application/json; charset=utf-8")
        .send(text);
    match response {
        Ok(resp) if resp.status().is_success() => Ok(()),
        _ => Err(()),
    }
}

pub fn device_name() -> String {
    std::env::var("COMPUTERNAME")
        .or_else(|_| std::env::var("HOSTNAME"))
        .unwrap_or_else(|_| "Windows PC".to_string())
}

fn install_panic_hook() {
    static INSTALLED: AtomicBool = AtomicBool::new(false);
    if INSTALLED.swap(true, Ordering::SeqCst) {
        return;
    }
    let previous = std::panic::take_hook();
    std::panic::set_hook(Box::new(move |info| {
        let message = if let Some(s) = info.payload().downcast_ref::<&str>() {
            (*s).to_string()
        } else if let Some(s) = info.payload().downcast_ref::<String>() {
            s.clone()
        } else {
            "panic".to_string()
        };
        let location = info
            .location()
            .map(|l| format!("{}:{}:{}", l.file(), l.line(), l.column()))
            .unwrap_or_default();
        let stack = std::backtrace::Backtrace::force_capture().to_string();
        report(
            "crash",
            &format!("{message} | at {location}"),
            &stack,
        );
        previous(info);
    }));
}
