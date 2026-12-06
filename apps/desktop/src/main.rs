//! Relay desktop: Slint window and tray on the main thread, the service on its
//! own tokio thread, joined by `UiCommand` / `ServiceEvent` (hard rule 7).
//!
//! `relay --hidden` starts in the tray (autostart); `--dev` equals
//! `RELAY_PROFILE=dev`. Environment:
//! `RELAY_PROFILE=dev` (port 9438, separate data dir), `RELAY_PORT`,
//! `RELAY_DATA_DIR`, `RELAY_NO_KEYCHAIN=1`, `RELAY_THEME=light|dark`.

mod instance;
mod qr;

use std::path::PathBuf;
use std::rc::Rc;
use std::time::Duration;

use relay_service::{Config, ServiceEvent, UiCommand};
use slint::{ComponentHandle, Model, ModelRc, SharedString, VecModel};
use tracing_subscriber::EnvFilter;

slint::include_modules!();

struct Profile {
    dev: bool,
    port: u16,
    data_dir: PathBuf,
}

fn profile() -> Profile {
    let dev = std::env::var("RELAY_PROFILE").as_deref() == Ok("dev")
        || std::env::args().any(|a| a == "--dev");
    let port = std::env::var("RELAY_PORT")
        .ok()
        .and_then(|p| p.parse().ok())
        .unwrap_or(if dev { 9438 } else { 9437 });
    let data_dir = std::env::var_os("RELAY_DATA_DIR")
        .map(PathBuf::from)
        .unwrap_or_else(|| {
            dirs::data_dir()
                .unwrap_or_else(|| PathBuf::from("."))
                .join(if dev { "relay-dev" } else { "relay" })
        });
    Profile {
        dev,
        port,
        data_dir,
    }
}

fn host_name() -> String {
    let h = gethostname::gethostname().to_string_lossy().to_string();
    let h = h.split('.').next().unwrap_or("").trim().to_string();
    if h.is_empty() { "Computer".into() } else { h }
}

fn main() {
    tracing_subscriber::fmt()
        .with_env_filter(
            EnvFilter::try_from_default_env().unwrap_or_else(|_| EnvFilter::new("info")),
        )
        .with_writer(std::io::stderr)
        .init();
    let hidden = std::env::args().any(|a| a == "--hidden");
    let p = profile();

    // A second launch focuses the running window and exits.
    let Some(focus_rx) = instance::claim(p.dev) else {
        tracing::info!("Relay is already running; asked it to show its window");
        return;
    };

    let window = AppWindow::new().expect("create window");
    let tray = RelayTray::new().expect("create tray");
    window.set_theme_override(match std::env::var("RELAY_THEME").as_deref() {
        Ok("light") => 1,
        Ok("dark") => 2,
        _ => 0,
    });
    let devices = Rc::new(VecModel::<DeviceRow>::default());
    window.set_devices(ModelRc::from(devices.clone()));

    let weak = window.as_weak();
    let tray_weak = tray.as_weak();
    let cmd = relay_service::spawn(
        Config {
            port: p.port,
            data_dir: p.data_dir.clone(),
            use_keychain: std::env::var("RELAY_NO_KEYCHAIN").is_err(),
            host_name: host_name(),
        },
        move |ev| {
            let (w, t) = (weak.clone(), tray_weak.clone());
            let _ = slint::invoke_from_event_loop(move || {
                if let (Some(w), Some(t)) = (w.upgrade(), t.upgrade()) {
                    apply(&w, &t, ev);
                }
            });
        },
    );

    {
        let c = cmd.clone();
        window.on_pair(move || {
            let _ = c.send(UiCommand::StartPairing);
        });
        let (c, w) = (cmd.clone(), window.as_weak());
        window.on_cancel_pairing(move || {
            let _ = c.send(UiCommand::CancelPairing);
            if let Some(w) = w.upgrade() {
                w.set_pairing_open(false);
                w.set_paired_name(SharedString::new());
            }
        });
        let (c, w) = (cmd.clone(), window.as_weak());
        window.on_forget(move |id| {
            if let Some(w) = w.upgrade() {
                let name = w
                    .get_devices()
                    .iter()
                    .find(|d| d.id == id)
                    .map(|d| d.name)
                    .unwrap_or_default();
                w.invoke_snack("forgot".into(), name, 0);
            }
            let _ = c.send(UiCommand::Forget(id.to_string()));
        });
        let c = cmd.clone();
        window.on_set_enabled(move |on| {
            let _ = c.send(UiCommand::SetEnabled(on));
        });
    }
    {
        let w = window.as_weak();
        tray.on_open_window(move || show(&w));
        let (c, w) = (cmd.clone(), window.as_weak());
        tray.on_pair(move || {
            show(&w);
            let _ = c.send(UiCommand::StartPairing);
        });
        let c = cmd.clone();
        tray.on_set_enabled(move |on| {
            let _ = c.send(UiCommand::SetEnabled(on));
        });
        tray.on_quit(|| {
            let _ = slint::quit_event_loop();
        });
    }

    // Focus requests from a second launch arrive on a plain thread.
    let w = window.as_weak();
    std::thread::spawn(move || {
        while focus_rx.recv().is_ok() {
            let w = w.clone();
            let _ = slint::invoke_from_event_loop(move || show(&w));
        }
    });

    // Without a StatusNotifierItem host (stock GNOME) there is no tray to come back
    // from, so the window is the app: closing it quits, and --hidden is ignored.
    let has_tray = tray_host_available();
    if !has_tray {
        tracing::warn!("no system tray host; closing the window quits Relay");
        window.window().on_close_requested(|| {
            let _ = slint::quit_event_loop();
            slint::CloseRequestResponse::HideWindow
        });
    }
    if !hidden || !has_tray {
        window.show().expect("show window");
    }
    // Closing the window hides it; the tray keeps Relay running until Quit.
    slint::run_event_loop_until_quit().expect("event loop");
    drop(cmd);
    std::thread::sleep(Duration::from_millis(50));
}

#[cfg(target_os = "linux")]
fn tray_host_available() -> bool {
    zbus::block_on(async {
        let c = zbus::Connection::session().await?;
        let name = zbus::names::BusName::try_from("org.kde.StatusNotifierWatcher")?;
        zbus::fdo::DBusProxy::new(&c)
            .await?
            .name_has_owner(name)
            .await
            .map_err(zbus::Error::from)
    })
    .unwrap_or(false)
}

#[cfg(not(target_os = "linux"))]
fn tray_host_available() -> bool {
    true
}

fn show(w: &slint::Weak<AppWindow>) {
    if let Some(w) = w.upgrade() {
        let _ = w.show();
        w.window().set_minimized(false);
    }
}

fn apply(w: &AppWindow, tray: &RelayTray, ev: ServiceEvent) {
    match ev {
        ServiceEvent::Ready { port } => w.set_port(port as i32),
        ServiceEvent::State {
            snapshot: s,
            battery,
        } => {
            let now = std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .map(|d| d.as_secs() as i64)
                .unwrap_or(0);
            let rows: Vec<DeviceRow> = s
                .devices
                .iter()
                .map(|d| {
                    let b = battery.get(&d.id);
                    DeviceRow {
                        id: d.id.clone().into(),
                        name: d.name.clone().into(),
                        online: d.online,
                        os: pretty_os(&d.os).into(),
                        fingerprint: d.fingerprint.clone().into(),
                        minutes_ago: ((now - d.last_seen).max(0) / 60) as i32,
                        has_battery: b.is_some(),
                        battery: b.map_or(0, |b| b.level as i32),
                        charging: b.is_some_and(|b| b.charging),
                    }
                })
                .collect();
            let model = w.get_devices();
            if let Some(vm) = model.as_any().downcast_ref::<VecModel<DeviceRow>>() {
                vm.set_vec(rows);
            }
            w.set_host_name(s.host_name.clone().into());
            w.set_fingerprint(s.fingerprint.clone().into());
            w.set_port(s.port as i32);
            w.set_enabled(s.enabled);
            w.set_addresses(
                s.addresses
                    .iter()
                    .map(|a| a.to_string())
                    .collect::<Vec<_>>()
                    .join(", ")
                    .into(),
            );
            match &s.pairing {
                Some(p) => {
                    if w.get_pairing_code() != p.code.as_str() {
                        let (path, size) = qr::path(&p.uri);
                        w.set_pairing_qr(path.into());
                        w.set_pairing_qr_size(size as i32);
                    }
                    w.set_pairing_code(p.code.clone().into());
                    w.set_pairing_seconds(p.expires_in.as_secs() as i32);
                    w.set_pairing_failures(p.failures as i32);
                    w.set_paired_name(SharedString::new());
                    w.set_pairing_open(true);
                }
                None => w.set_pairing_code(SharedString::new()),
            }
            let online: Vec<_> = s.devices.iter().filter(|d| d.online).collect();
            tray.set_enabled(s.enabled);
            tray.set_toggle_checked(s.enabled);
            tray.set_connected(s.enabled && !online.is_empty());
            tray.set_online_count(online.len() as i32);
            tray.set_phone_name(
                online
                    .first()
                    .map(|d| d.name.clone())
                    .unwrap_or_default()
                    .into(),
            );
            let b = online.first().and_then(|d| battery.get(&d.id));
            tray.set_has_battery(b.is_some());
            tray.set_battery(b.map_or(0, |b| b.level as i32));
        }
        ServiceEvent::Paired { name, fingerprint } => {
            w.set_paired_name(name.into());
            w.set_paired_fingerprint(fingerprint.into());
            w.set_pairing_open(true);
        }
        ServiceEvent::PairFailed { name, failures } => {
            w.invoke_snack("pair_failed".into(), name.into(), failures as i32)
        }
        ServiceEvent::LowBattery { name, level } => {
            w.invoke_snack("low_battery".into(), name.into(), level as i32)
        }
        ServiceEvent::Fatal { code, detail } => {
            tracing::error!("{code}: {detail}");
            let _ = w.show();
            w.invoke_snack(code.into(), detail.into(), w.get_port());
        }
    }
}

/// `android-16` from the phone's hello, shown as "Android 16" (a proper noun, not prose).
fn pretty_os(os: &str) -> String {
    match os.split_once('-') {
        Some(("android", v)) => format!("Android {v}"),
        _ => String::new(),
    }
}
