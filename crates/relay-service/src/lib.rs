//! The desktop service (doc 04 §3): owns the tokio runtime, the store, the
//! link and the features. The UI sends [`UiCommand`]s and receives
//! [`ServiceEvent`]s; no local control port exists (hard rule 7).

pub mod autostart;
mod sleep;

use std::collections::HashMap;
use std::net::{Ipv4Addr, Ipv6Addr, SocketAddr, SocketAddrV4, SocketAddrV6};
use std::path::PathBuf;
use std::sync::Arc;
use std::time::{Duration, Instant};

use anyhow::{Context, Result};
use relay_feature::Feature;
use relay_link::{Link, LinkEvent, Snapshot};
use relay_store::Store;
use socket2::{Domain, Protocol, SockAddr, Socket, Type};
use tokio::sync::mpsc::{UnboundedReceiver, UnboundedSender, unbounded_channel};

pub use relay_link::{DeviceView, PAIRING_TTL, PairingView};

const PING_TIMEOUT: Duration = Duration::from_secs(6);
const WAKE_REANNOUNCE_DELAY: Duration = Duration::from_secs(3);

#[derive(Debug, Clone, PartialEq)]
pub enum UiCommand {
    StartPairing,
    CancelPairing,
    Forget(String),
    /// Send a user-initiated `ping {"user": true}` to a paired phone.
    Ping(String),
    SetEnabled(bool),
    SetAutostart(bool),
    /// `"system"`, `"light"`, or `"dark"`.
    SetTheme(String),
    /// Connect the phone over Bluetooth hands-free automatically.
    SetCallsBtAuto(bool),
    /// `"pause"`, `"lower"` or `"none"`: what a call does to this computer's media.
    SetCallMedia(String),
    /// `"stable"`, `"beta"` or `"alpha"`: which releases the desktop updater offers.
    SetUpdateChannel(String),
    /// Network change: re-announce mDNS.
    Reannounce,
    /// System resumed from sleep: re-announce mDNS and probe live links.
    Wake,
    /// Retry starting the service after a fatal error; no-op when running.
    Retry,
    /// A feature frame for one phone, built by that feature crate's helpers (never from raw UI text).
    Send(String, relay_core::protocol::Frame),
    /// Files the person picked, offered to one phone (`share.*`).
    SendFiles(String, Vec<PathBuf>),
    /// Stop a transfer either way, by its hex `xfer` id.
    CancelTransfer(String),
    /// Add (`id: None`) or change a run command; the phone sees only its name.
    SaveCommand {
        id: Option<i64>,
        name: String,
        command: String,
    },
    RemoveCommand(i64),
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct BatteryState {
    pub level: u8,
    pub charging: bool,
}

/// Data for the UI; the UI owns every word shown to the person.
#[derive(Debug, Clone, PartialEq)]
pub enum ServiceEvent {
    Ready {
        port: u16,
    },
    State {
        snapshot: Snapshot,
        battery: HashMap<String, BatteryState>,
    },
    Settings {
        autostart: bool,
        theme: String,
        calls_bt_auto: bool,
        call_media: String,
        /// `"stable"`, `"beta"` or `"alpha"`; empty until the user picks one (follow the installed build).
        update_channel: String,
    },
    Paired {
        name: String,
        fingerprint: String,
    },
    PairFailed {
        name: String,
        failures: u8,
    },
    LowBattery {
        name: String,
        level: u8,
    },
    /// A paired phone sent a user-initiated ping to this computer.
    Pinged {
        name: String,
    },
    /// A paired phone answered our user ping.
    PingAck {
        name: String,
        rtt_ms: u32,
    },
    /// Our user ping could not be delivered or timed out.
    PingFailed {
        name: String,
    },
    /// The service cannot run; `code` is one of `port_in_use`, `keychain`, `store`, `tls`, `server`.
    Fatal {
        code: &'static str,
        port: u16,
        detail: String,
    },
    /// The run commands defined on this computer, as `(id, name, command)`.
    Commands(Vec<(i64, String, String)>),
    /// Cleaned data from a feature crate (`calls`, `notif`, `media`, `photos`), as JSON.
    Feature {
        device_id: String,
        feature: &'static str,
        data: serde_json::Value,
    },
}

pub struct Config {
    pub dev: bool,
    pub port: u16,
    pub data_dir: PathBuf,
    pub use_keychain: bool,
    pub host_name: String,
    /// Where files from a phone land (photos now, shares later); nothing from a peer is written elsewhere.
    pub received_dir: PathBuf,
    /// Where mirrored-screen video goes (the desktop's decoder); `None` drops it.
    pub screen_sink: Option<relay_feature_screen::Sink>,
}

/// Every feature the desktop ships. A new feature adds one crate and one line here.
fn features(
    received_dir: PathBuf,
    share: Arc<relay_feature_share::Share>,
    commands: Arc<relay_feature_commands::Commands>,
    screen_sink: Option<relay_feature_screen::Sink>,
) -> Vec<Arc<dyn Feature>> {
    let sink = screen_sink.unwrap_or_else(|| Arc::new(|_: &str, _: u64, _: &[u8]| {}));
    vec![
        Arc::new(relay_feature_battery::Battery),
        Arc::new(relay_feature_calls::Calls),
        Arc::new(relay_feature_notifications::Notifications),
        Arc::new(relay_feature_media::Media),
        Arc::new(relay_feature_photos::Photos::new(received_dir)),
        Arc::new(relay_feature_apps::Apps),
        Arc::new(relay_feature_screen::Screen::new(sink)),
        Arc::new(relay_feature_clipboard::Clipboard),
        Arc::new(relay_feature_find::Find),
        Arc::new(relay_feature_commands::Lock),
        commands,
        share,
    ]
}

/// Where the UI sends [`UiCommand`]s.
pub type CommandSender = UnboundedSender<UiCommand>;

/// Handle to the running service thread; shuts down the listener and mDNS cleanly.
pub struct ServiceHandle {
    tx: Option<UnboundedSender<UiCommand>>,
    shutdown_tx: tokio::sync::watch::Sender<bool>,
    thread: Option<std::thread::JoinHandle<()>>,
}

impl ServiceHandle {
    pub fn sender(&self) -> CommandSender {
        self.tx
            .as_ref()
            .expect("service sender requested after shutdown")
            .clone()
    }

    pub fn shutdown(mut self) {
        self.shutdown_inner();
    }

    fn shutdown_inner(&mut self) {
        let _ = self.shutdown_tx.send(true);
        self.tx.take();
        if let Some(thread) = self.thread.take() {
            let (done_tx, done_rx) = std::sync::mpsc::channel();
            std::thread::spawn(move || {
                let _ = thread.join();
                let _ = done_tx.send(());
            });
            if done_rx.recv_timeout(Duration::from_secs(2)).is_err() {
                tracing::warn!("relay-service thread did not exit within 2s");
            }
        }
    }
}

impl Drop for ServiceHandle {
    fn drop(&mut self) {
        if self.thread.is_some() {
            self.shutdown_inner();
        }
    }
}

/// Starts the service on its own thread and runtime. `emit` runs on the
/// service thread; the UI hops to its own thread itself.
pub fn spawn(cfg: Config, emit: impl Fn(ServiceEvent) + Send + Sync + 'static) -> ServiceHandle {
    let (tx, mut rx) = unbounded_channel::<UiCommand>();
    let (shutdown_tx, mut shutdown_rx) = tokio::sync::watch::channel(false);
    let self_tx = tx.clone();
    let thread = std::thread::Builder::new()
        .name("relay-service".into())
        .spawn(move || {
            // Two workers are plenty for a handful of phones and keep idle cost low.
            let rt = tokio::runtime::Builder::new_multi_thread()
                .worker_threads(2)
                .enable_all()
                .build()
                .expect("tokio runtime");
            rt.block_on(async move {
                sleep::spawn(self_tx.clone());
                loop {
                    if *shutdown_rx.borrow() {
                        break;
                    }
                    match run(&cfg, self_tx.clone(), &mut rx, &mut shutdown_rx, &emit).await {
                        Ok(()) => break,
                        Err((code, e)) => {
                            emit(ServiceEvent::Fatal {
                                code,
                                port: cfg.port,
                                detail: format!("{e:#}"),
                            });
                            if !wait_for_retry(&mut rx, &mut shutdown_rx).await {
                                break;
                            }
                        }
                    }
                }
            });
        })
        .expect("spawn service thread");
    ServiceHandle {
        tx: Some(tx),
        shutdown_tx,
        thread: Some(thread),
    }
}

type Fail = (&'static str, anyhow::Error);

async fn wait_for_retry(
    rx: &mut UnboundedReceiver<UiCommand>,
    shutdown_rx: &mut tokio::sync::watch::Receiver<bool>,
) -> bool {
    loop {
        if *shutdown_rx.borrow() {
            return false;
        }
        tokio::select! {
            cmd = rx.recv() => match cmd {
                Some(UiCommand::Retry) => return true,
                Some(_) => continue,
                None => return false,
            },
            res = shutdown_rx.changed() => {
                if res.is_err() || *shutdown_rx.borrow() {
                    return false;
                }
            }
        }
    }
}

fn is_addr_family_unsupported(err: &std::io::Error) -> bool {
    if err.kind() == std::io::ErrorKind::Unsupported {
        return true;
    }
    #[cfg(any(target_os = "linux", target_os = "android"))]
    let unsupported_codes: &[i32] = &[97, 93]; // EAFNOSUPPORT, EPROTONOSUPPORT
    #[cfg(target_os = "macos")]
    let unsupported_codes: &[i32] = &[47, 43]; // EAFNOSUPPORT, EPROTONOSUPPORT
    #[cfg(windows)]
    let unsupported_codes: &[i32] = &[10047, 10043]; // WSAEAFNOSUPPORT, WSAEPROTONOSUPPORT
    #[cfg(not(any(
        target_os = "linux",
        target_os = "android",
        target_os = "macos",
        windows
    )))]
    let unsupported_codes: &[i32] = &[];

    err.raw_os_error()
        .is_some_and(|code| unsupported_codes.contains(&code))
}

fn bind_v6_dual_stack(port: u16) -> std::io::Result<std::net::TcpListener> {
    let socket = Socket::new(Domain::IPV6, Type::STREAM, Some(Protocol::TCP))?;
    socket.set_only_v6(false)?;
    #[cfg(unix)]
    socket.set_reuse_address(true)?;
    let addr = SocketAddr::V6(SocketAddrV6::new(Ipv6Addr::UNSPECIFIED, port, 0, 0));
    socket.bind(&SockAddr::from(addr))?;
    socket.listen(128)?;
    socket.set_nonblocking(true)?;
    Ok(socket.into())
}

fn bind_v4_only(port: u16) -> std::io::Result<std::net::TcpListener> {
    let socket = Socket::new(Domain::IPV4, Type::STREAM, Some(Protocol::TCP))?;
    #[cfg(unix)]
    socket.set_reuse_address(true)?;
    let addr = SocketAddr::V4(SocketAddrV4::new(Ipv4Addr::UNSPECIFIED, port));
    socket.bind(&SockAddr::from(addr))?;
    socket.listen(128)?;
    socket.set_nonblocking(true)?;
    Ok(socket.into())
}

fn bind_dual_stack_once(port: u16) -> std::io::Result<tokio::net::TcpListener> {
    let std_listener = match bind_v6_dual_stack(port) {
        Ok(l) => l,
        Err(e) if is_addr_family_unsupported(&e) => {
            tracing::debug!("IPv6 unavailable ({e}); falling back to IPv4");
            bind_v4_only(port)?
        }
        Err(e) => return Err(e),
    };
    tokio::net::TcpListener::from_std(std_listener)
}

async fn bind_dual_stack(port: u16) -> std::io::Result<tokio::net::TcpListener> {
    const MAX_ATTEMPTS: usize = 6;
    for attempt in 1..=MAX_ATTEMPTS {
        match bind_dual_stack_once(port) {
            Ok(listener) => return Ok(listener),
            Err(e) if e.kind() == std::io::ErrorKind::AddrInUse && attempt < MAX_ATTEMPTS => {
                tokio::time::sleep(Duration::from_millis(100)).await;
            }
            Err(e) => return Err(e),
        }
    }
    unreachable!()
}

fn cmd_list(store: &Store) -> Vec<relay_feature_commands::Cmd> {
    store
        .commands()
        .unwrap_or_default()
        .into_iter()
        .map(|(id, name, command)| relay_feature_commands::Cmd { id, name, command })
        .collect()
}

async fn run(
    cfg: &Config,
    self_tx: UnboundedSender<UiCommand>,
    rx: &mut UnboundedReceiver<UiCommand>,
    shutdown_rx: &mut tokio::sync::watch::Receiver<bool>,
    emit: &(impl Fn(ServiceEvent) + Send + Sync),
) -> std::result::Result<(), Fail> {
    let store = Arc::new(
        Store::open(&cfg.data_dir.join("relay.db"), cfg.use_keychain).map_err(|e| ("store", e))?,
    );
    if let Ok(None) = store.host_name() {
        let _ = store.set_host_name(&cfg.host_name);
    }
    let name = store
        .host_name()
        .ok()
        .flatten()
        .unwrap_or(cfg.host_name.clone());

    let autostart_ctl = autostart::Autostart::for_profile(cfg.dev);
    let mut autostart_on = match (store.autostart().ok().flatten(), &autostart_ctl) {
        (Some(saved), Some(ctl)) => {
            if ctl.is_enabled() != saved
                && let Err(e) = ctl.set_enabled(saved)
            {
                tracing::warn!("sync autostart failed: {e:#}");
            }
            ctl.is_enabled()
        }
        (None, Some(ctl)) if !cfg.dev => {
            // On by default for release installs (doc 09 §2).
            let ok = match ctl.set_enabled(true) {
                Ok(()) => true,
                Err(e) => {
                    tracing::warn!("enable default autostart failed: {e:#}");
                    false
                }
            };
            let _ = store.set_autostart(ok);
            ok
        }
        (None, Some(ctl)) => ctl.is_enabled(),
        (_, None) => false,
    };
    let mut theme = store
        .theme()
        .ok()
        .flatten()
        .filter(|t| matches!(t.as_str(), "system" | "light" | "dark"))
        .unwrap_or_else(|| "system".into());

    let mut calls_bt_auto = store.calls_bt_auto().unwrap_or(true);
    let mut call_media = store.call_media().unwrap_or_else(|_| "pause".into());
    let mut update_channel = store.update_channel().ok().flatten().unwrap_or_default();

    let (ev_tx, mut ev_rx) = unbounded_channel::<LinkEvent>();
    let mdns = if cfg.dev {
        relay_link::MDNS_SERVICE_DEV
    } else {
        relay_link::MDNS_SERVICE
    };
    let share = Arc::new(relay_feature_share::Share::new(cfg.received_dir.clone()));
    let commands = Arc::new(relay_feature_commands::Commands::new(cmd_list(&store)));
    let link = Link::new(
        store,
        cfg.port,
        name,
        mdns,
        features(
            cfg.received_dir.clone(),
            share.clone(),
            commands.clone(),
            cfg.screen_sink.clone(),
        ),
        ev_tx,
    )
    .context("identity")
    .map_err(|e| ("keychain", e))?;
    let tls = relay_link::tls_acceptor().map_err(|e| ("tls", e))?;
    let listener = bind_dual_stack(cfg.port)
        .await
        .map_err(|e| ("port_in_use", e.into()))?;
    tracing::info!(
        "listening on :{}, data in {}",
        cfg.port,
        cfg.data_dir.display()
    );
    let mut server_handle = tokio::spawn(link.clone().serve_with_shutdown(
        listener,
        tls,
        shutdown_rx.clone(),
    ));
    emit(ServiceEvent::Ready { port: cfg.port });

    let mut battery: HashMap<String, BatteryState> = HashMap::new();
    let mut low: HashMap<String, bool> = HashMap::new();
    let mut pending_pings: HashMap<u64, (String, Instant)> = HashMap::new();
    emit(ServiceEvent::Settings {
        autostart: autostart_on,
        theme: theme.clone(),
        calls_bt_auto,
        call_media: call_media.clone(),
        update_channel: update_channel.clone(),
    });
    emit(ServiceEvent::State {
        snapshot: link.snapshot(),
        battery: battery.clone(),
    });
    emit(ServiceEvent::Commands(
        link.store.commands().unwrap_or_default(),
    ));
    // Only ticks while a pairing code is showing or a ping is awaiting pong: zero idle CPU.
    let mut tick = tokio::time::interval(Duration::from_secs(1));
    let mut pairing_shown = false;

    loop {
        let need_tick = pairing_shown || !pending_pings.is_empty();
        tokio::select! {
            cmd = rx.recv() => {
                let Some(cmd) = cmd else {
                    let _ = server_handle.await;
                    return Ok(());
                };
                let r: Result<()> = match cmd {
                    UiCommand::StartPairing => { link.start_pairing(); Ok(()) }
                    UiCommand::CancelPairing => { link.cancel_pairing(); Ok(()) }
                    UiCommand::Forget(id) => {
                        low.remove(&id);
                        link.forget(&id)
                    }
                    UiCommand::Ping(id) => {
                        let device_name = link
                            .store
                            .device(&id)
                            .ok()
                            .flatten()
                            .map(|d| d.name)
                            .unwrap_or_default();
                        match link.ping(&id, true) {
                            Some(req_id) => {
                                pending_pings.insert(req_id, (device_name, Instant::now()));
                            }
                            None => emit(ServiceEvent::PingFailed { name: device_name }),
                        }
                        Ok(())
                    }
                    UiCommand::SetEnabled(on) => link.set_enabled(on),
                    UiCommand::SetAutostart(on) => {
                        let res = if let Some(ctl) = &autostart_ctl {
                            ctl.set_enabled(on).and_then(|()| {
                                link.store.set_autostart(on)?;
                                autostart_on = ctl.is_enabled();
                                Ok(())
                            })
                        } else {
                            autostart_on = false;
                            Ok(())
                        };
                        emit(ServiceEvent::Settings {
                            autostart: autostart_on,
                            theme: theme.clone(),
                            calls_bt_auto,
                            call_media: call_media.clone(),
                            update_channel: update_channel.clone(),
                        });
                        res
                    }
                    UiCommand::SetTheme(mode) => {
                        let normalized = match mode.as_str() {
                            "light" => "light",
                            "dark" => "dark",
                            _ => "system",
                        };
                        theme = normalized.to_owned();
                        let res = link.store.set_theme(&theme);
                        emit(ServiceEvent::Settings {
                            autostart: autostart_on,
                            theme: theme.clone(),
                            calls_bt_auto,
                            call_media: call_media.clone(),
                            update_channel: update_channel.clone(),
                        });
                        res
                    }
                    UiCommand::SetCallsBtAuto(on) => {
                        calls_bt_auto = on;
                        let res = link.store.set_calls_bt_auto(on);
                        emit(ServiceEvent::Settings {
                            autostart: autostart_on,
                            theme: theme.clone(),
                            calls_bt_auto,
                            call_media: call_media.clone(),
                            update_channel: update_channel.clone(),
                        });
                        res
                    }
                    UiCommand::SetCallMedia(mode) => {
                        call_media = match mode.as_str() {
                            "lower" => "lower",
                            "none" => "none",
                            _ => "pause",
                        }
                        .to_owned();
                        let res = link.store.set_call_media(&call_media);
                        emit(ServiceEvent::Settings {
                            autostart: autostart_on,
                            theme: theme.clone(),
                            calls_bt_auto,
                            call_media: call_media.clone(),
                            update_channel: update_channel.clone(),
                        });
                        res
                    }
                    UiCommand::SetUpdateChannel(channel) => {
                        update_channel = match channel.as_str() {
                            "beta" => "beta",
                            "alpha" => "alpha",
                            _ => "stable",
                        }
                        .to_owned();
                        let res = link.store.set_update_channel(&update_channel);
                        emit(ServiceEvent::Settings {
                            autostart: autostart_on,
                            theme: theme.clone(),
                            calls_bt_auto,
                            call_media: call_media.clone(),
                            update_channel: update_channel.clone(),
                        });
                        res
                    }
                    UiCommand::Reannounce => { link.reannounce(); Ok(()) }
                    UiCommand::Wake => {
                        link.on_wake();
                        // Re-announce once more after Wi-Fi DHCP finishes resuming.
                        let tx = self_tx.clone();
                        tokio::spawn(async move {
                            tokio::time::sleep(WAKE_REANNOUNCE_DELAY).await;
                            let _ = tx.send(UiCommand::Reannounce);
                        });
                        Ok(())
                    }
                    UiCommand::Retry => Ok(()),
                    UiCommand::Send(id, frame) => {
                        if !link.send(&id, frame) {
                            tracing::info!("feature frame for offline device {id} dropped");
                        }
                        Ok(())
                    }
                    UiCommand::SendFiles(id, paths) => {
                        share.send_files(&id, paths);
                        Ok(())
                    }
                    UiCommand::CancelTransfer(xfer) => {
                        share.cancel(&xfer);
                        Ok(())
                    }
                    UiCommand::SaveCommand { id, name, command } => {
                        let r = match relay_feature_commands::clean(&name, &command) {
                            Some((n, c)) => link.store.save_command(id, &n, &c),
                            None => Ok(()),
                        };
                        commands.set(cmd_list(&link.store));
                        emit(ServiceEvent::Commands(link.store.commands().unwrap_or_default()));
                        r
                    }
                    UiCommand::RemoveCommand(id) => {
                        let r = link.store.remove_command(id);
                        commands.set(cmd_list(&link.store));
                        emit(ServiceEvent::Commands(link.store.commands().unwrap_or_default()));
                        r
                    }
                };
                if let Err(e) = r {
                    tracing::warn!("command failed: {e:#}");
                }
            }
            Some(ev) = ev_rx.recv() => match ev {
                LinkEvent::Changed => {
                    let snap = link.snapshot();
                    pairing_shown = snap.pairing.is_some();
                    // A phone that went offline has a stale battery level; drop it.
                    battery.retain(|id, _| snap.devices.iter().any(|d| d.online && &d.id == id));
                    emit(ServiceEvent::State { snapshot: snap, battery: battery.clone() });
                }
                LinkEvent::Paired { name, fingerprint, .. } => emit(ServiceEvent::Paired { name, fingerprint }),
                LinkEvent::PairFailed { name, failures } => emit(ServiceEvent::PairFailed { name, failures }),
                LinkEvent::Pinged { name, .. } => emit(ServiceEvent::Pinged { name }),
                LinkEvent::Pong { id, .. } => {
                    if let Some((name, sent_at)) = pending_pings.remove(&id) {
                        let rtt_ms = sent_at.elapsed().as_millis().min(u32::MAX as u128) as u32;
                        emit(ServiceEvent::PingAck { name, rtt_ms });
                    }
                }
                LinkEvent::Feature(fe) if fe.feature == "battery" => {
                    let level = fe.data["level"].as_u64().unwrap_or(0).min(100) as u8;
                    let charging = fe.data["charging"].as_bool().unwrap_or(false);
                    let is_low = fe.data["low"].as_bool().unwrap_or(false) && !charging;
                    let was_low = low.insert(fe.device_id.clone(), is_low).unwrap_or(false);
                    if is_low && !was_low {
                        let name = link.store.device(&fe.device_id).ok().flatten().map(|d| d.name).unwrap_or_default();
                        emit(ServiceEvent::LowBattery { name, level });
                    }
                    battery.insert(fe.device_id, BatteryState { level, charging });
                    emit(ServiceEvent::State { snapshot: link.snapshot(), battery: battery.clone() });
                }
                // Every other feature hands over cleaned data; the UI owns how it looks.
                LinkEvent::Feature(fe) => emit(ServiceEvent::Feature {
                    device_id: fe.device_id,
                    feature: fe.feature,
                    data: fe.data,
                }),
            },
            _ = tick.tick(), if need_tick => {
                if pairing_shown && link.snapshot().pairing.is_none() {
                    pairing_shown = false;
                    link.cancel_pairing();
                    emit(ServiceEvent::State { snapshot: link.snapshot(), battery: battery.clone() });
                }
                let now = Instant::now();
                let expired: Vec<u64> = pending_pings
                    .iter()
                    .filter_map(|(id, (_, at))| (now.duration_since(*at) >= PING_TIMEOUT).then_some(*id))
                    .collect();
                for id in expired {
                    if let Some((name, _)) = pending_pings.remove(&id) {
                        emit(ServiceEvent::PingFailed { name });
                    }
                }
            }
            res = &mut server_handle => {
                if *shutdown_rx.borrow() {
                    return Ok(());
                }
                let detail = match res {
                    Ok(Ok(())) => anyhow::anyhow!("server exited unexpectedly"),
                    Ok(Err(e)) => e,
                    Err(e) => anyhow::anyhow!("server task failed: {e}"),
                };
                return Err(("server", detail));
            }
            res = shutdown_rx.changed() => {
                if res.is_err() || *shutdown_rx.borrow() {
                    let _ = server_handle.await;
                    return Ok(());
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicU64, Ordering};

    struct TempDir(PathBuf);

    impl TempDir {
        fn new(prefix: &str) -> Self {
            static COUNTER: AtomicU64 = AtomicU64::new(1);
            let n = COUNTER.fetch_add(1, Ordering::Relaxed);
            let path = std::env::temp_dir().join(format!("{prefix}-{}-{n}", std::process::id()));
            std::fs::create_dir_all(&path).unwrap();
            Self(path)
        }

        fn path(&self) -> &std::path::Path {
            &self.0
        }
    }

    impl Drop for TempDir {
        fn drop(&mut self) {
            let _ = std::fs::remove_dir_all(&self.0);
        }
    }

    #[tokio::test]
    async fn dual_stack_bind_serves_ipv4_and_ipv6_loopback() {
        let listener = bind_dual_stack(0).await.unwrap();
        let port = listener.local_addr().unwrap().port();
        let accept_task = tokio::spawn(async move {
            let _ = listener.accept().await.unwrap();
            if tokio::net::TcpListener::bind("[::1]:0").await.is_ok() {
                let _ = listener.accept().await.unwrap();
            }
        });

        let v4 = tokio::net::TcpStream::connect(("127.0.0.1", port)).await;
        assert!(v4.is_ok(), "127.0.0.1 connect failed: {v4:?}");

        if tokio::net::TcpListener::bind("[::1]:0").await.is_ok() {
            let v6 = tokio::net::TcpStream::connect(("::1", port)).await;
            assert!(v6.is_ok(), "[::1] connect failed: {v6:?}");
        }

        accept_task.await.unwrap();
    }

    #[tokio::test]
    async fn port_in_use_recovers_on_retry() {
        let blocker = bind_dual_stack(0).await.unwrap();
        let port = blocker.local_addr().unwrap().port();
        let dir = TempDir::new("relay-service-retry");
        let (ev_tx, mut ev_rx) = tokio::sync::mpsc::unbounded_channel();

        let handle = spawn(
            Config {
                dev: true,
                port,
                data_dir: dir.path().to_path_buf(),
                use_keychain: false,
                host_name: "TestPC".into(),
                received_dir: dir.path().join("received"),
                screen_sink: None,
            },
            move |ev| {
                let _ = ev_tx.send(ev);
            },
        );

        let fatal = loop {
            let ev = tokio::time::timeout(Duration::from_secs(5), ev_rx.recv())
                .await
                .expect("timed out waiting for Fatal")
                .expect("event channel closed");
            if let ServiceEvent::Fatal {
                code,
                port: p,
                detail,
            } = ev
            {
                break (code, p, detail);
            }
        };
        assert_eq!(fatal.0, "port_in_use");
        assert_eq!(fatal.1, port);

        drop(blocker);
        handle.sender().send(UiCommand::Retry).unwrap();

        let ready_port = loop {
            let ev = tokio::time::timeout(Duration::from_secs(5), ev_rx.recv())
                .await
                .expect("timed out waiting for Ready")
                .expect("event channel closed");
            if let ServiceEvent::Ready { port: p } = ev {
                break p;
            }
        };
        assert_eq!(ready_port, port);

        handle.shutdown();
    }

    #[tokio::test]
    async fn shutdown_releases_port_immediately() {
        let probe = bind_dual_stack(0).await.unwrap();
        let port = probe.local_addr().unwrap().port();
        drop(probe);

        let dir = TempDir::new("relay-service-shutdown");
        let (ev_tx, mut ev_rx) = tokio::sync::mpsc::unbounded_channel();

        let handle = spawn(
            Config {
                dev: true,
                port,
                data_dir: dir.path().to_path_buf(),
                use_keychain: false,
                host_name: "TestPC".into(),
                received_dir: dir.path().join("received"),
                screen_sink: None,
            },
            move |ev| {
                let _ = ev_tx.send(ev);
            },
        );

        loop {
            let ev = tokio::time::timeout(Duration::from_secs(5), ev_rx.recv())
                .await
                .expect("timed out waiting for Ready")
                .expect("event channel closed");
            if let ServiceEvent::Ready { port: p } = ev {
                assert_eq!(p, port);
                break;
            }
        }

        handle.shutdown();

        // Port must be immediately rebindable with no retry sleep.
        let rebound = bind_dual_stack_once(port);
        assert!(
            rebound.is_ok(),
            "port still held after shutdown: {rebound:?}"
        );
    }
}
