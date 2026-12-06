//! The desktop service (doc 04 §3): owns the tokio runtime, the store, the
//! link and the features. The UI sends [`UiCommand`]s and receives
//! [`ServiceEvent`]s; no local control port exists (hard rule 7).

pub mod autostart;
mod sleep;

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::Arc;
use std::time::{Duration, Instant};

use anyhow::{Context, Result};
use relay_feature::Feature;
use relay_link::{Link, LinkEvent, Snapshot};
use relay_store::Store;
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
    /// Network change: re-announce mDNS.
    Reannounce,
    /// System resumed from sleep: re-announce mDNS and probe live links.
    Wake,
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
    /// The service cannot run; `code` is one of `port_in_use`, `keychain`, `store`.
    Fatal {
        code: &'static str,
        detail: String,
    },
}

pub struct Config {
    pub dev: bool,
    pub port: u16,
    pub data_dir: PathBuf,
    pub use_keychain: bool,
    pub host_name: String,
}

/// Every feature the desktop ships. A new feature adds one crate and one line here.
fn features() -> Vec<Arc<dyn Feature>> {
    vec![Arc::new(relay_feature_battery::Battery)]
}

/// Starts the service on its own thread and runtime. `emit` runs on the
/// service thread; the UI hops to its own thread itself.
pub fn spawn(
    cfg: Config,
    emit: impl Fn(ServiceEvent) + Send + Sync + 'static,
) -> UnboundedSender<UiCommand> {
    let (tx, mut rx) = unbounded_channel::<UiCommand>();
    let self_tx = tx.clone();
    std::thread::Builder::new()
        .name("relay-service".into())
        .spawn(move || {
            // Two workers are plenty for a handful of phones and keep idle cost low.
            let rt = tokio::runtime::Builder::new_multi_thread()
                .worker_threads(2)
                .enable_all()
                .build()
                .expect("tokio runtime");
            rt.block_on(async move {
                if let Err((code, e)) = run(cfg, self_tx, &mut rx, &emit).await {
                    emit(ServiceEvent::Fatal {
                        code,
                        detail: format!("{e:#}"),
                    });
                }
            });
        })
        .expect("spawn service thread");
    tx
}

type Fail = (&'static str, anyhow::Error);

async fn run(
    cfg: Config,
    self_tx: UnboundedSender<UiCommand>,
    rx: &mut UnboundedReceiver<UiCommand>,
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

    let (ev_tx, mut ev_rx) = unbounded_channel::<LinkEvent>();
    let link = Link::new(store, cfg.port, name, features(), ev_tx)
        .context("identity")
        .map_err(|e| ("keychain", e))?;
    let listener = tokio::net::TcpListener::bind(("0.0.0.0", cfg.port))
        .await
        .map_err(|e| ("port_in_use", e.into()))?;
    tracing::info!(
        "listening on :{}, data in {}",
        cfg.port,
        cfg.data_dir.display()
    );
    tokio::spawn(link.clone().serve(listener));
    sleep::spawn(self_tx.clone());
    emit(ServiceEvent::Ready { port: cfg.port });

    let mut battery: HashMap<String, BatteryState> = HashMap::new();
    let mut low: HashMap<String, bool> = HashMap::new();
    let mut pending_pings: HashMap<u64, (String, Instant)> = HashMap::new();
    emit(ServiceEvent::Settings {
        autostart: autostart_on,
        theme: theme.clone(),
    });
    emit(ServiceEvent::State {
        snapshot: link.snapshot(),
        battery: battery.clone(),
    });
    // Only ticks while a pairing code is showing or a ping is awaiting pong: zero idle CPU.
    let mut tick = tokio::time::interval(Duration::from_secs(1));
    let mut pairing_shown = false;

    loop {
        let need_tick = pairing_shown || !pending_pings.is_empty();
        tokio::select! {
            cmd = rx.recv() => {
                let Some(cmd) = cmd else { return Ok(()) };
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
                LinkEvent::Feature(_) => {}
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
        }
    }
}
