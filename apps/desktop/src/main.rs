//! Relay desktop: Slint window and tray on the main thread, the service on its
//! own tokio thread, joined by `UiCommand` / `ServiceEvent` (hard rule 7).
//!
//! `relay --hidden` starts in the tray (autostart); `--dev` equals
//! `RELAY_PROFILE=dev`. Environment:
//! `RELAY_PROFILE=dev` (port 9438, separate data dir), `RELAY_PORT`,
//! `RELAY_DATA_DIR`, `RELAY_NO_KEYCHAIN=1`, `RELAY_THEME=light|dark`.

#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod bluez;
mod call_window;
mod clipboard;
mod features;
mod instance;
mod local_media;
mod mirror;
mod mpris;
mod notify;
mod qr;
mod ring;
mod telephony;
mod update;

use std::path::PathBuf;
use std::rc::Rc;

use relay_service::{CommandSender, Config, ServiceEvent, UiCommand};
use slint::{ComponentHandle, Model, ModelRc, SharedString, VecModel};
use tracing_subscriber::EnvFilter;

slint::include_modules!();

struct Profile {
    dev: bool,
    port: u16,
    data_dir: PathBuf,
    received_dir: PathBuf,
}

/// Where Relay keeps its own files (the ring chime); set once in `main`.
static DATA_DIR: std::sync::OnceLock<PathBuf> = std::sync::OnceLock::new();

/// How long this computer rings the phone before giving up, if the phone never answers.
const RING_PHONE_FOR: std::time::Duration = std::time::Duration::from_secs(60);

thread_local! {
    /// The service sender, for events that answer the phone (UI thread only).
    static CMD: std::cell::RefCell<Option<CommandSender>> = const { std::cell::RefCell::new(None) };
    /// The phone that is ringing this computer.
    static RINGER: std::cell::RefCell<Option<String>> = const { std::cell::RefCell::new(None) };
    /// Players Relay paused for the current call; `None` while no call holds media.
    static PAUSED: std::cell::RefCell<Option<std::sync::Arc<std::sync::Mutex<Vec<mpris::Held>>>>> = const { std::cell::RefCell::new(None) };
}

/// Ringing or on a call: pause or lower media (the Calls setting) and pop up; back to idle: undo after 2 s.
fn on_call_state(w: &AppWindow, state: &str) {
    // 0 pause, 1 lower volume, 2 leave media alone.
    let mode = w.get_call_media();
    PAUSED.with(|p| {
        let mut p = p.borrow_mut();
        if state != "idle" && p.is_none() && mode != 2 {
            let held = std::sync::Arc::new(std::sync::Mutex::new(Vec::new()));
            *p = Some(held.clone());
            std::thread::spawn(move || *held.lock().unwrap() = mpris::hold_playing(mode == 1));
        } else if state == "idle"
            && let Some(held) = p.take()
        {
            std::thread::spawn(move || {
                std::thread::sleep(std::time::Duration::from_secs(2));
                mpris::resume(std::mem::take(&mut *held.lock().unwrap()));
            });
        }
    });
    // Check Bluetooth hands-free off the UI thread whenever a call starts.
    if state != "idle" {
        let w = w.as_weak();
        std::thread::spawn(move || {
            let ready = telephony::ready();
            let _ = w.upgrade_in_event_loop(move |_| call_window::set_bt_ready(ready));
        });
    }
    if state == "ringing" {
        let who = if w.get_call_name().is_empty() {
            w.get_call_number()
        } else {
            w.get_call_name()
        };
        let who = if who.is_empty() {
            SharedString::from("Unknown caller")
        } else {
            who
        };
        notify::send(
            w.get_app_name().to_string(),
            format!("Incoming call: {who}"),
            w.get_phone_name().to_string(),
            true,
        );
    }
    // The call shows in its own corner window; the main window stays where the user left it.
    call_window::sync(w);
}

/// Asks phone `id` whether it is bonded to this computer over Bluetooth; `bond` makes this computer pairable and
/// asks the phone to bond now (doc 06 §4). BlueZ calls block, so they run off the UI thread.
fn ask_bt(c: CommandSender, id: String, bond: bool) {
    std::thread::spawn(move || {
        if bond && let Err(e) = bluez::make_pairable() {
            tracing::warn!("make Bluetooth pairable: {e}");
        }
        if let Some((mac, name)) = bluez::adapter() {
            let _ = c.send(UiCommand::Send(
                id,
                relay_feature_calls::bt_frame(&mac, &name, bond),
            ));
        }
    });
}

/// Ring a phone from this computer; the button turns into Stop until the phone stops or a minute passes.
fn ring_phone(w: &AppWindow, c: &CommandSender, id: &str) {
    if c.send(UiCommand::Send(
        id.to_string(),
        relay_feature_find::ring_frame(),
    ))
    .is_err()
    {
        return;
    }
    w.set_ringing_id(id.into());
    let (w, id) = (w.as_weak(), id.to_string());
    slint::Timer::single_shot(RING_PHONE_FOR, move || {
        if let Some(w) = w.upgrade()
            && w.get_ringing_id() == id.as_str()
        {
            w.set_ringing_id(SharedString::new());
        }
    });
}

/// The phone's `find.*`: ring or stop this computer, or the phone stopped its own ringing.
fn on_find(w: &AppWindow, c: &CommandSender, device_id: &str, op: &str) {
    if op == "ring" {
        let name = w
            .get_devices()
            .iter()
            .find(|d| d.id == device_id)
            .map(|d| d.name)
            .unwrap_or_default();
        RINGER.with(|r| *r.borrow_mut() = Some(device_id.to_string()));
        w.set_computer_ringing_name(name);
        w.set_computer_ringing(true);
        show(&w.as_weak());
        let (weak, c) = (w.as_weak(), c.clone());
        let dir = DATA_DIR.get().cloned().unwrap_or_else(std::env::temp_dir);
        ring::start(&dir, move || {
            // Rang for the whole time without anyone stopping it: tidy up both sides.
            let _ = weak.upgrade_in_event_loop(move |w| stop_computer_ring(&w, &c));
        });
        return;
    }
    if w.get_ringing_id() == device_id {
        w.set_ringing_id(SharedString::new());
    }
    if RINGER.with(|r| r.borrow().as_deref() == Some(device_id)) {
        RINGER.with(|r| r.borrow_mut().take());
        ring::stop();
        w.set_computer_ringing(false);
    }
}

/// Stop ringing this computer and tell the phone that rang it.
fn stop_computer_ring(w: &AppWindow, c: &CommandSender) {
    ring::stop();
    w.set_computer_ringing(false);
    if let Some(id) = RINGER.with(|r| r.borrow_mut().take()) {
        let _ = c.send(UiCommand::Send(id, relay_feature_find::stop_frame()));
    }
}

/// Opens a file or folder with the system's default app, off the UI thread.
pub(crate) fn open_path(path: PathBuf) {
    std::thread::spawn(move || {
        #[cfg(target_os = "linux")]
        let r = std::process::Command::new("xdg-open").arg(&path).status();
        #[cfg(windows)]
        let r = std::process::Command::new("explorer").arg(&path).status();
        #[cfg(not(any(target_os = "linux", windows)))]
        let r = std::process::Command::new("open").arg(&path).status();
        if let Err(e) = r {
            tracing::warn!("could not open a saved file: {e}");
        }
    });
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
                .join(data_dir_name(dev))
        });
    // Downloads/Relay (doc 09); the dev build keeps its own folder.
    let received_dir = dirs::download_dir()
        .unwrap_or_else(|| data_dir.clone())
        .join(if dev { "Relay Dev" } else { "Relay" });
    Profile {
        dev,
        port,
        data_dir,
        received_dir,
    }
}

fn data_dir_name(dev: bool) -> &'static str {
    if cfg!(windows) {
        if dev { "Relay-dev" } else { "Relay" }
    } else if dev {
        "relay-dev"
    } else {
        "relay"
    }
}

fn host_name() -> String {
    let h = gethostname::gethostname().to_string_lossy().to_string();
    let h = h.split('.').next().unwrap_or("").trim().to_string();
    if h.is_empty() { "Computer".into() } else { h }
}

fn theme_to_int(mode: &str) -> i32 {
    match mode {
        "light" => 1,
        "dark" => 2,
        _ => 0,
    }
}

fn int_to_theme(mode: i32) -> &'static str {
    match mode {
        1 => "light",
        2 => "dark",
        _ => "system",
    }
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
    let _ = DATA_DIR.set(p.data_dir.clone());

    // A second launch focuses the running window and exits.
    let Some(mut instance_guard) = instance::claim(p.dev) else {
        tracing::info!("Relay is already running; asked it to show its window");
        return;
    };
    let focus_rx = instance_guard.take_focus_rx();

    // Winit is the only backend Relay builds; the hook keeps the call window from stealing focus.
    if let Err(e) = slint::BackendSelector::new()
        .backend_name("winit".into())
        .with_winit_window_attributes_hook(call_window::attributes)
        .select()
    {
        tracing::warn!("select winit backend: {e}");
    }
    let window = AppWindow::new().expect("create window");
    // Wayland and X11 docks match this to `relay.desktop` (scripts/install-linux.sh) for the icon.
    let _ = slint::set_xdg_app_id("relay");
    // At login Relay can start before the shell's tray host: wait for it, or the tray
    // icon fails and the hidden start turns into an open window.
    let has_tray = if hidden {
        wait_for_tray_host(std::time::Duration::from_secs(10))
    } else {
        tray_host_available()
    };
    let tray = RelayTray::new().expect("create tray");
    let env_theme = match std::env::var("RELAY_THEME").as_deref() {
        Ok("light") => Some(1),
        Ok("dark") => Some(2),
        _ => None,
    };
    let host = host_name();
    window.set_theme_override(env_theme.unwrap_or(0));
    window.set_dev(p.dev);
    window.set_host_name(host.clone().into());
    window.set_port(p.port as i32);
    tray.set_port(p.port as i32);
    let devices = Rc::new(VecModel::<DeviceRow>::default());
    window.set_devices(ModelRc::from(devices.clone()));

    let weak = window.as_weak();
    let tray_weak = tray.as_weak();
    let service = relay_service::spawn(
        Config {
            dev: p.dev,
            port: p.port,
            data_dir: p.data_dir.clone(),
            use_keychain: std::env::var("RELAY_NO_KEYCHAIN").is_err(),
            host_name: host,
            received_dir: p.received_dir.clone(),
            screen_sink: Some(mirror::sink()),
        },
        move |ev| {
            let (w, t) = (weak.clone(), tray_weak.clone());
            let _ = slint::invoke_from_event_loop(move || {
                if let (Some(w), Some(t)) = (w.upgrade(), t.upgrade()) {
                    apply(&w, &t, ev, env_theme);
                    // A phone going offline mid-call also closes the call window.
                    call_window::sync(&w);
                }
            });
        },
    );
    let cmd = service.sender();
    CMD.with(|c| *c.borrow_mut() = Some(cmd.clone()));

    {
        let c = cmd.clone();
        local_media::init(move |m| {
            let _ = c.send(m);
        });
        mpris::watch(|players| {
            let _ = slint::invoke_from_event_loop(move || local_media::set_players(players));
        });
    }

    {
        // Desktop to phone is automatic (doc 02): every new copy goes to the phone on show.
        let c = cmd.clone();
        clipboard::watch(move |text| {
            let c = c.clone();
            let _ = slint::invoke_from_event_loop(move || {
                if let Some(m) = clip_cmd(&text) {
                    let _ = c.send(m);
                }
            });
        });
    }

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
        window.on_ping(move |id| {
            let _ = c.send(UiCommand::Ping(id.to_string()));
        });
        let c = cmd.clone();
        window.on_set_enabled(move |on| {
            let _ = c.send(UiCommand::SetEnabled(on));
        });
        let c = cmd.clone();
        window.on_set_autostart(move |on| {
            let _ = c.send(UiCommand::SetAutostart(on));
        });
        let (c, w) = (cmd.clone(), window.as_weak());
        window.on_set_theme(move |mode| {
            if let Some(w) = w.upgrade() {
                w.set_theme_choice(mode);
                if env_theme.is_none() {
                    w.set_theme_override(mode);
                }
            }
            let _ = c.send(UiCommand::SetTheme(int_to_theme(mode).into()));
        });
        let c = cmd.clone();
        window.on_retry_backend(move || {
            let _ = c.send(UiCommand::Retry);
        });
        update::wire(&window, cmd.clone(), p.dev, p.data_dir.clone());
        let c = cmd.clone();
        let send_current = move |frame: Option<relay_core::protocol::Frame>| {
            if let (Some(f), Some((id, _))) = (frame, features::current_phone()) {
                let _ = c.send(UiCommand::Send(id, f));
            }
        };
        let (c1, c2, c3) = (cmd.clone(), cmd.clone(), cmd.clone());
        mirror::init(
            move |id| {
                let f = relay_feature_screen::start_frame(relay_feature_screen::DEFAULT_MAX, None);
                let _ = c1.send(UiCommand::Send(id.to_string(), f));
            },
            move |id| {
                let _ = c2.send(UiCommand::Send(
                    id.to_string(),
                    relay_feature_screen::stop_frame(),
                ));
            },
            move |id, f| {
                let _ = c3.send(UiCommand::Send(id.to_string(), f));
            },
        );
        // Like the phone's own Phone Link: an app opens on the phone and shows in the screen window.
        let (c, w) = (cmd.clone(), window.as_weak());
        window.on_app_open(move |pkg, label| {
            let (Some(w), Some((id, name))) = (w.upgrade(), features::current_phone()) else {
                return;
            };
            w.invoke_snack("app_opening".into(), label, 0);
            let frame = if mirror::streaming(&id) {
                relay_feature_apps::open_frame(&pkg)
            } else {
                mirror::open(&id, &name, w.get_is_dark());
                Some(relay_feature_screen::start_frame(
                    relay_feature_screen::DEFAULT_MAX,
                    Some(&pkg),
                ))
            };
            if let Some(f) = frame {
                let _ = c.send(UiCommand::Send(id, f));
            }
        });
        let (c, w) = (cmd.clone(), window.as_weak());
        window.on_mirror_start(move || {
            let (Some(w), Some((id, name))) = (w.upgrade(), features::current_phone()) else {
                return;
            };
            mirror::open(&id, &name, w.get_is_dark());
            let f = relay_feature_screen::start_frame(relay_feature_screen::DEFAULT_MAX, None);
            let _ = c.send(UiCommand::Send(id, f));
        });
        let w = window.as_weak();
        window.on_apps_search(move |q| {
            if let Some(w) = w.upgrade() {
                features::apps_search(&w, &q);
            }
        });
        let send = send_current.clone();
        window.on_notif_dismiss(move |key| send(relay_feature_notifications::dismiss_frame(&key)));
        let send = send_current.clone();
        window.on_notif_act(move |key, id, reply| {
            let reply = (!reply.is_empty()).then_some(reply.as_str());
            send(relay_feature_notifications::action_frame(
                &key,
                id.max(0) as u32,
                reply,
            ));
        });
        let send = send_current.clone();
        window.on_media_cmd(move |player, cmd, value| {
            send(relay_feature_media::cmd_frame(
                &player,
                &cmd,
                Some(value as i64),
            ));
        });
        let (send, w) = (send_current.clone(), window.as_weak());
        window.on_photo_open(move |id| {
            if let Some(path) = features::saved_photo(&id) {
                return open_path(path);
            }
            if let Some(w) = w.upgrade() {
                features::photo_saving(&w, &id);
            }
            send(relay_feature_photos::get_frame(&id));
        });
        let c2 = cmd.clone();
        window.on_files_send(move || {
            let Some((id, _)) = features::current_phone() else {
                return;
            };
            let c = c2.clone();
            // The portal dialog blocks until the person picks: keep it off the UI thread.
            std::thread::spawn(move || {
                if let Some(paths) = rfd::FileDialog::new().pick_files() {
                    let _ = c.send(UiCommand::SendFiles(id, paths));
                }
            });
        });
        let c2 = cmd.clone();
        window.on_files_cancel(move |xfer| {
            let _ = c2.send(UiCommand::CancelTransfer(xfer.to_string()));
        });
        window.on_files_open(|path| open_path(PathBuf::from(path.as_str())));
        let received = p.received_dir.clone();
        window.on_photos_open_folder(move || {
            let _ = std::fs::create_dir_all(&received);
            open_path(received.clone());
        });
        let c = cmd.clone();
        window.on_set_calls_bt_auto(move |on| {
            let _ = c.send(UiCommand::SetCallsBtAuto(on));
        });
        let (c, w) = (cmd.clone(), window.as_weak());
        window.on_set_call_media(move |mode| {
            if let Some(w) = w.upgrade() {
                w.set_call_media(mode);
            }
            let mode = match mode {
                1 => "lower",
                2 => "none",
                _ => "pause",
            };
            let _ = c.send(UiCommand::SetCallMedia(mode.into()));
        });
        let c = cmd.clone();
        let setup = move || {
            if let Some((id, _)) = features::current_phone() {
                ask_bt(c.clone(), id, true);
            }
        };
        let s = setup.clone();
        window.on_setup_calls_bt(s);
        bluez::watch_media();
        // Calls PipeWire Telephony sees over Bluetooth join the phone's calls.state (doc 07 §4).
        let w = window.as_weak();
        telephony::watch_calls(move |calls| {
            let _ = w.upgrade_in_event_loop(move |w| {
                if let Some(state) = features::set_local_calls(&w, calls) {
                    on_call_state(&w, &state);
                }
            });
        });
        let send = send_current.clone();
        call_window::init(
            &window,
            move |cmd| send(relay_feature_calls::cmd_frame(cmd)),
            || {
                std::thread::spawn(|| {
                    if let Err(e) = telephony::continue_here() {
                        tracing::warn!("continue call here: {e}");
                        let _ = slint::invoke_from_event_loop(call_window::set_failed);
                    }
                });
            },
            setup,
        );
        let (c, w) = (cmd.clone(), window.as_weak());
        window.on_ring(move |id| {
            if let Some(w) = w.upgrade() {
                ring_phone(&w, &c, &id);
            }
        });
        let (c, w) = (cmd.clone(), window.as_weak());
        window.on_stop_ring(move |id| {
            let _ = c.send(UiCommand::Send(
                id.to_string(),
                relay_feature_find::stop_frame(),
            ));
            if let Some(w) = w.upgrade() {
                w.set_ringing_id(SharedString::new());
            }
        });
        let (c, w) = (cmd.clone(), window.as_weak());
        window.on_stop_computer_ring(move || {
            if let Some(w) = w.upgrade() {
                stop_computer_ring(&w, &c);
            }
        });
        let c = cmd.clone();
        window.on_save_command(move |id, name, command| {
            let _ = c.send(UiCommand::SaveCommand {
                id: (id >= 0).then_some(id as i64),
                name: name.to_string(),
                command: command.to_string(),
            });
        });
        let c = cmd.clone();
        window.on_remove_command(move |id| {
            let _ = c.send(UiCommand::RemoveCommand(id as i64));
        });
        let send = send_current;
        window.on_notif_dismiss_all(move || {
            for key in features::notif_keys() {
                send(relay_feature_notifications::dismiss_frame(&key));
            }
        });
        let w = window.as_weak();
        window.on_dial_backspace(move || {
            if let Some(w) = w.upgrade() {
                let mut n = w.get_dial_number().to_string();
                n.pop();
                w.set_dial_number(n.into());
            }
        });
        let (c, w) = (cmd.clone(), window.as_weak());
        window.on_dial(move |number| {
            let (Some(w), Some((id, name))) = (w.upgrade(), features::current_phone()) else {
                return;
            };
            match relay_feature_calls::dial_frame(&number) {
                Some(frame) => {
                    let _ = c.send(UiCommand::Send(id, frame));
                    w.invoke_snack("dialing".into(), name.into(), 0);
                }
                None => w.invoke_snack("bad_number".into(), SharedString::new(), 0),
            }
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
        let (c, t) = (cmd.clone(), tray.as_weak());
        tray.on_ping(move || {
            if let Some(t) = t.upgrade() {
                let id = t.get_phone_id();
                if !id.is_empty() {
                    let _ = c.send(UiCommand::Ping(id.to_string()));
                }
            }
        });
        let (c, t, w) = (cmd.clone(), tray.as_weak(), window.as_weak());
        tray.on_ring(move || {
            if let (Some(t), Some(w)) = (t.upgrade(), w.upgrade()) {
                let id = t.get_phone_id();
                if !id.is_empty() {
                    ring_phone(&w, &c, &id);
                }
            }
        });
        let c = cmd.clone();
        tray.on_send_clipboard(move || {
            let c = c.clone();
            std::thread::spawn(move || {
                if let Some(text) = clipboard::read() {
                    let _ = slint::invoke_from_event_loop(move || {
                        if let Some(m) = clip_cmd(&text) {
                            let _ = c.send(m);
                        }
                    });
                }
            });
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
    if let Some(focus_rx) = focus_rx {
        let w = window.as_weak();
        std::thread::spawn(move || {
            while focus_rx.recv().is_ok() {
                let w = w.clone();
                let _ = slint::invoke_from_event_loop(move || show(&w));
            }
        });
    }

    // Without a StatusNotifierItem host (stock GNOME) closing still only hides the window, so the
    // phone link stays up; launching Relay again reopens it, and Settings shows Quit.
    if !has_tray {
        tracing::warn!("no system tray host; Quit is in Settings");
    }
    window.set_has_tray(has_tray);
    window.on_quit(|| {
        let _ = slint::quit_event_loop();
    });
    // A hidden start (login) stays headless even without a tray: launching Relay again opens the window.
    if !hidden {
        window.show().expect("show window");
    }
    // Closing the window hides it; the tray keeps Relay running until Quit.
    slint::run_event_loop_until_quit().expect("event loop");
    drop(cmd);
    drop(tray);
    drop(window);
    service.shutdown();
    drop(instance_guard);
    // After an update the new binary is in place and the lock is free: start on it.
    if update::RESTART.load(std::sync::atomic::Ordering::SeqCst) {
        update::restart();
    }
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

/// True once a tray host is up, false if none appears within `timeout`.
// shortcut: polls every 250 ms, only at a hidden start; a NameOwnerChanged wait would avoid it if login ever gets slow.
fn wait_for_tray_host(timeout: std::time::Duration) -> bool {
    let until = std::time::Instant::now() + timeout;
    loop {
        if tray_host_available() {
            return true;
        }
        if std::time::Instant::now() >= until {
            return false;
        }
        std::thread::sleep(std::time::Duration::from_millis(250));
    }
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

/// Clipboard text for the phone the pages show; `None` when no phone is online.
fn clip_cmd(text: &str) -> Option<UiCommand> {
    let (id, _) = features::current_phone()?;
    Some(UiCommand::Send(
        id,
        relay_feature_clipboard::set_frame(text)?,
    ))
}

fn apply(w: &AppWindow, tray: &RelayTray, ev: ServiceEvent, env_theme: Option<i32>) {
    match ev {
        ServiceEvent::Ready { port } => {
            w.set_port(port as i32);
            w.set_backend_listening(true);
            w.set_backend_error_code(SharedString::new());
            w.set_backend_error_detail(SharedString::new());
            tray.set_port(port as i32);
            tray.set_backend_listening(true);
            tray.set_backend_error_code(SharedString::new());
        }
        ServiceEvent::Settings {
            autostart,
            theme,
            calls_bt_auto,
            call_media,
            update_channel,
        } => {
            update::on_settings(w, &update_channel);
            w.set_autostart(autostart);
            w.set_calls_bt_auto(calls_bt_auto);
            w.set_call_media(match call_media.as_str() {
                "lower" => 1,
                "none" => 2,
                _ => 0,
            });
            let mode = theme_to_int(&theme);
            w.set_theme_choice(mode);
            if env_theme.is_none() {
                w.set_theme_override(mode);
            }
        }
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
            // A phone that just came online: ask whether it is bonded over Bluetooth, to connect it for calls.
            let was_online: Vec<SharedString> =
                model.iter().filter(|r| r.online).map(|r| r.id).collect();
            if let Some(c) = CMD.with(|c| c.borrow().clone()) {
                for r in rows
                    .iter()
                    .filter(|r| r.online && !was_online.contains(&r.id))
                {
                    ask_bt(c.clone(), r.id.to_string(), false);
                }
            }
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
            w.set_online_count(online.len() as i32);
            let ids: Vec<_> = online
                .iter()
                .map(|d| (d.id.clone(), d.name.clone()))
                .collect();
            features::set_online(w, &ids);
            mirror::offline(&ids);
            local_media::set_online(&ids.iter().map(|(id, _)| id.clone()).collect::<Vec<_>>());
            tray.set_port(s.port as i32);
            tray.set_enabled(s.enabled);
            tray.set_toggle_checked(s.enabled);
            tray.set_connected(s.enabled && !online.is_empty());
            tray.set_online_count(online.len() as i32);
            tray.set_phone_id(
                online
                    .first()
                    .map(|d| d.id.clone())
                    .unwrap_or_default()
                    .into(),
            );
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
            let n = level as i32;
            let name_s: SharedString = name.into();
            w.invoke_snack("low_battery".into(), name_s.clone(), n);
            notify::send(
                w.get_app_name().to_string(),
                w.invoke_notify_title("low_battery".into(), name_s.clone(), n)
                    .to_string(),
                w.invoke_notify_body("low_battery".into(), name_s, n)
                    .to_string(),
                true,
            );
        }
        ServiceEvent::Pinged { name } => {
            let name_s: SharedString = name.into();
            w.invoke_snack("pinged".into(), name_s.clone(), 0);
            notify::send(
                w.get_app_name().to_string(),
                w.invoke_notify_title("pinged".into(), name_s.clone(), 0)
                    .to_string(),
                w.invoke_notify_body("pinged".into(), name_s, 0).to_string(),
                false,
            );
        }
        ServiceEvent::PingAck { name, rtt_ms } => {
            w.invoke_snack("ping_ack".into(), name.into(), rtt_ms as i32);
        }
        ServiceEvent::PingFailed { name } => {
            w.invoke_snack("ping_failed".into(), name.into(), 0);
        }
        ServiceEvent::Commands(list) => {
            let rows: Vec<CommandRow> = list
                .into_iter()
                .map(|(id, name, command)| CommandRow {
                    id: id.clamp(0, i32::MAX as i64) as i32,
                    name: name.into(),
                    command: command.into(),
                })
                .collect();
            w.set_commands(ModelRc::from(Rc::new(VecModel::from(rows))));
        }
        ServiceEvent::Feature {
            device_id,
            feature: "find",
            data,
        } => {
            if let Some(c) = CMD.with(|c| c.borrow().clone()) {
                on_find(w, &c, &device_id, data["op"].as_str().unwrap_or_default());
            }
        }
        ServiceEvent::Feature {
            feature: "cmd",
            data,
            ..
        } => {
            let name: SharedString = data["name"].as_str().unwrap_or_default().into();
            if data["op"] == "ran" {
                w.invoke_snack("cmd_ran".into(), name.clone(), 0);
                notify::send(
                    w.get_app_name().to_string(),
                    w.invoke_notify_title("cmd_ran".into(), name.clone(), 0)
                        .to_string(),
                    w.invoke_notify_body("cmd_ran".into(), name, 0).to_string(),
                    false,
                );
            } else {
                w.invoke_snack("cmd_failed".into(), name, 0);
            }
        }
        ServiceEvent::Feature {
            feature: "calls",
            data,
            ..
        } if data["op"] == "handoff" => {
            // The phone's "Continue on computer": open SCO here, as the call window's Continue here does.
            std::thread::spawn(|| {
                if let Err(e) = telephony::continue_here() {
                    tracing::warn!("continue call here: {e}");
                    let _ = slint::invoke_from_event_loop(call_window::set_failed);
                }
            });
        }
        ServiceEvent::Feature {
            feature: "lock",
            data,
            ..
        } => {
            if data["op"] == "failed" {
                w.invoke_snack("lock_failed".into(), SharedString::new(), 0);
            }
        }
        ServiceEvent::Feature {
            feature: "clip",
            data,
            ..
        } => {
            if let Some(text) = data["text"].as_str().map(str::to_owned) {
                std::thread::spawn(move || clipboard::set(&text));
                w.invoke_snack("clip_received".into(), w.get_phone_name(), 0);
            }
        }
        ServiceEvent::Feature {
            device_id,
            feature,
            data,
        } => match features::apply(w, &device_id, feature, &data) {
            features::Effect::Popup(title, text, icon) => {
                let summary = if title.is_empty() {
                    w.get_phone_name().to_string()
                } else {
                    title
                };
                notify::send_with_icon(w.get_app_name().to_string(), summary, text, false, icon);
            }
            features::Effect::Saved(path, name) => {
                w.invoke_snack("photo_saved".into(), name.into(), 0);
                open_path(path);
            }
            features::Effect::Failed => {
                w.invoke_snack("photo_failed".into(), SharedString::new(), 0)
            }
            features::Effect::Screen(op, width, height, reason, control) => {
                mirror::event(&device_id, &op, width, height, &reason, control)
            }
            features::Effect::AppFailed(reason, label) => {
                let kind = match reason.as_str() {
                    "overlay" => "app_overlay",
                    "gone" => "app_gone",
                    _ => "app_failed",
                };
                w.invoke_snack(kind.into(), label.into(), 0)
            }
            features::Effect::Call(state) => on_call_state(w, &state),
            features::Effect::BtStatus(bonded, name) => {
                // No Bluetooth permission on the phone reads as `bonded:false, name:""`: still try the only bonded
                // hands-free phone, which `connect_phone` falls back to.
                w.set_calls_bt_bonded(bonded);
                if (bonded || name.is_empty()) && w.get_calls_bt_auto() {
                    std::thread::spawn(move || {
                        if let Err(e) = bluez::connect_phone(&name) {
                            tracing::warn!("connect phone for calls: {e}");
                        }
                    });
                }
            }
            features::Effect::FileReceived(name) => {
                let name_s: SharedString = name.into();
                w.invoke_snack("file_received".into(), name_s.clone(), 0);
                notify::send(
                    w.get_app_name().to_string(),
                    w.invoke_notify_title("file_received".into(), name_s.clone(), 0)
                        .to_string(),
                    w.invoke_notify_body("file_received".into(), name_s, 0)
                        .to_string(),
                    false,
                );
            }
            features::Effect::FileSent(name) => w.invoke_snack("file_sent".into(), name.into(), 0),
            features::Effect::FileFailed => {
                w.invoke_snack("file_failed".into(), SharedString::new(), 0)
            }
            features::Effect::OpenUrl(url) => {
                // The share crate let through only http and https links.
                open_path(PathBuf::from(url));
                w.invoke_snack("link_opened".into(), w.get_phone_name(), 0);
            }
            features::Effect::Text(text) => {
                std::thread::spawn(move || clipboard::set(&text));
                w.invoke_snack("text_received".into(), w.get_phone_name(), 0);
            }
            features::Effect::MediaCmd(player, cmd, value) => {
                // Hard rule 5: a player the person resumed from the phone is no longer Relay's to resume.
                if cmd == "play" {
                    PAUSED.with(|p| {
                        if let Some(held) = p.borrow().as_ref() {
                            held.lock()
                                .unwrap()
                                .retain(|h| *h != mpris::Held::Paused(player.clone()));
                        }
                    });
                }
                std::thread::spawn(move || mpris::command(&player, &cmd, value));
            }
            features::Effect::None => {}
        },
        ServiceEvent::Fatal { code, port, detail } => {
            tracing::error!("{code} (port {port}): {detail}");
            w.set_port(port as i32);
            w.set_backend_listening(false);
            w.set_backend_error_code(code.into());
            w.set_backend_error_detail(detail.clone().into());
            tray.set_port(port as i32);
            tray.set_backend_listening(false);
            tray.set_backend_error_code(code.into());
            let _ = w.show();
            w.invoke_snack(code.into(), detail.into(), port as i32);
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

#[cfg(test)]
mod tests {
    use super::data_dir_name;

    #[test]
    fn data_dir_name_matches_platform() {
        if cfg!(windows) {
            assert_eq!(data_dir_name(false), "Relay");
            assert_eq!(data_dir_name(true), "Relay-dev");
        } else {
            assert_eq!(data_dir_name(false), "relay");
            assert_eq!(data_dir_name(true), "relay-dev");
        }
    }
}
