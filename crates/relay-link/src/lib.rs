//! The desktop end of the Relay link (doc 04 §3, doc 05, doc 06): one TLS
//! WebSocket server, the pairing secret, mDNS, and a session per phone that
//! hands frames to the features by namespace.

mod discovery;
mod pairing;
mod server;
mod tls;

use std::collections::HashMap;
use std::net::IpAddr;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use relay_core::crypto::KeyPair;
use relay_core::protocol::{Frame, PROTOCOL_VERSION, t};
use relay_core::{b64, fingerprint};
use relay_feature::{Feature, FeatureEvent};
use relay_store::Store;
use tokio::sync::mpsc::{UnboundedSender, unbounded_channel};

pub use discovery::lan_addresses;
pub use pairing::{MAX_FAILURES, TTL as PAIRING_TTL};
pub use relay_core::protocol::MDNS_SERVICE;
pub use tls::acceptor as tls_acceptor;

/// The desktop's dev profile announces its own type, so prod phones never see it (and dev phones see only it).
pub const MDNS_SERVICE_DEV: &str = "_relaydev._tcp.local.";

/// What the link tells the service. Data only: the UI owns the words.
#[derive(Debug, Clone, PartialEq)]
pub enum LinkEvent {
    /// Devices, online set or pairing state changed; re-read [`Link::snapshot`].
    Changed,
    Paired {
        id: String,
        name: String,
        fingerprint: String,
    },
    PairFailed {
        name: String,
        failures: u8,
    },
    /// A peer sent a user-initiated `ping {"user": true}` (doc 05 §5).
    Pinged {
        device_id: String,
        name: String,
    },
    /// A peer answered one of our `ping` frames with `pong`.
    Pong {
        device_id: String,
        id: u64,
    },
    Feature(FeatureEvent),
}

#[derive(Debug, Clone, PartialEq)]
pub struct DeviceView {
    pub id: String,
    pub name: String,
    pub online: bool,
    pub fingerprint: String,
    pub last_seen: i64,
    pub os: String,
}

#[derive(Debug, Clone, PartialEq)]
pub struct PairingView {
    pub code: String,
    pub uri: String,
    pub expires_in: Duration,
    pub failures: u8,
}

#[derive(Debug, Clone, PartialEq)]
pub struct Snapshot {
    pub host_name: String,
    pub fingerprint: String,
    pub port: u16,
    pub enabled: bool,
    pub addresses: Vec<IpAddr>,
    pub devices: Vec<DeviceView>,
    pub pairing: Option<PairingView>,
}

pub(crate) struct Conn {
    pub device_id: String,
    pub os: String,
    pub out: UnboundedSender<Frame>,
}

pub struct Link {
    pub store: Arc<Store>,
    pub host_id: String,
    pub keys: KeyPair,
    pub port: u16,
    pub os: String,
    pub app_version: String,
    name: Mutex<String>,
    pub(crate) pairing: Mutex<Option<pairing::Pairing>>,
    pub(crate) conns: Mutex<HashMap<u64, Conn>>,
    next_conn: AtomicU64,
    next_req: AtomicU64,
    pub(crate) features: Vec<Arc<dyn Feature>>,
    pub(crate) events: UnboundedSender<LinkEvent>,
    pub(crate) feature_events: UnboundedSender<FeatureEvent>,
    enabled: AtomicBool,
    advert: Mutex<Option<discovery::Advert>>,
}

impl Link {
    /// Call inside a tokio runtime: it spawns the feature-event forwarder.
    pub fn new(
        store: Arc<Store>,
        port: u16,
        name: String,
        mdns_service: &'static str,
        features: Vec<Arc<dyn Feature>>,
        events: UnboundedSender<LinkEvent>,
    ) -> anyhow::Result<Arc<Self>> {
        let (host_id, keys) = store.identity()?;
        let enabled = store.enabled()?;
        let (feature_events, mut fe_rx) = unbounded_channel::<FeatureEvent>();
        let fwd = events.clone();
        tokio::spawn(async move {
            while let Some(e) = fe_rx.recv().await {
                let _ = fwd.send(LinkEvent::Feature(e));
            }
        });
        Ok(Arc::new(Self {
            store,
            host_id,
            keys,
            port,
            os: std::env::consts::OS.to_string(),
            app_version: env!("CARGO_PKG_VERSION").to_string(),
            name: Mutex::new(name),
            pairing: Mutex::new(None),
            conns: Mutex::new(HashMap::new()),
            next_conn: AtomicU64::new(1),
            next_req: AtomicU64::new(1),
            features,
            events,
            feature_events,
            enabled: AtomicBool::new(enabled),
            advert: Mutex::new(discovery::Advert::new(mdns_service)),
        }))
    }

    /// Serve phones on `listener` until the process ends.
    pub async fn serve(self: Arc<Self>, listener: tokio::net::TcpListener) -> anyhow::Result<()> {
        let tls = tls::acceptor()?;
        let (_tx, rx) = tokio::sync::watch::channel(false);
        self.serve_with_shutdown(listener, tls, rx).await
    }

    /// Serve phones on `listener` until `shutdown` becomes `true`, then withdraw mDNS and close connections.
    pub async fn serve_with_shutdown(
        self: Arc<Self>,
        listener: tokio::net::TcpListener,
        tls: tokio_rustls::TlsAcceptor,
        shutdown: tokio::sync::watch::Receiver<bool>,
    ) -> anyhow::Result<()> {
        if self.enabled() {
            self.advertise();
        }
        let res = server::serve_with_shutdown(self.clone(), listener, tls, shutdown).await;
        self.shutdown();
        res
    }

    /// Withdraw mDNS advertising, cancel active pairing, and close connected links cleanly.
    pub fn shutdown(&self) {
        if let Some(a) = self.advert.lock().unwrap().as_mut() {
            a.withdraw();
        }
        self.cancel_pairing();
        let conns = std::mem::take(&mut *self.conns.lock().unwrap());
        for c in conns.into_values() {
            let _ = c.out.send(Frame::new(t::PAUSED, serde_json::json!({})));
        }
    }

    pub fn name(&self) -> String {
        self.name.lock().unwrap().clone()
    }

    pub fn pk_b64(&self) -> String {
        b64(self.keys.public.as_bytes())
    }

    pub fn enabled(&self) -> bool {
        self.enabled.load(Ordering::Relaxed)
    }

    fn advertise(&self) {
        if let Some(a) = self.advert.lock().unwrap().as_mut() {
            a.publish(&self.host_id, &self.name(), &self.pk_b64(), self.port);
        }
    }

    /// Re-announce after a network change or a wake from sleep.
    pub fn reannounce(&self) {
        if self.enabled() {
            self.advertise();
            let _ = self.events.send(LinkEvent::Changed);
        }
    }

    /// Wake from suspend/hibernate: re-announce mDNS and send a liveness ping to
    /// any existing sessions so half-open sockets after sleep fail promptly.
    pub fn on_wake(&self) {
        if !self.enabled() {
            return;
        }
        self.advertise();
        let ids: Vec<String> = self
            .conns
            .lock()
            .unwrap()
            .values()
            .map(|c| c.device_id.clone())
            .collect();
        for device_id in ids {
            let _ = self.ping(&device_id, false);
        }
        let _ = self.events.send(LinkEvent::Changed);
    }

    /// Send a `ping` frame to a device; returns the request id if queued.
    /// `user: true` asks the phone to show a user-visible ping notification/toast.
    pub fn ping(&self, device_id: &str, user: bool) -> Option<u64> {
        let id = self.next_req.fetch_add(1, Ordering::Relaxed);
        let body = if user {
            serde_json::json!({ "user": true })
        } else {
            serde_json::json!({})
        };
        self.send(device_id, Frame::request(t::PING, id, body))
            .then_some(id)
    }

    /// The tray toggle: off tells phones `paused` and stops advertising, so
    /// they wait instead of retrying in a loop.
    pub fn set_enabled(&self, on: bool) -> anyhow::Result<()> {
        self.store.set_enabled(on)?;
        self.enabled.store(on, Ordering::Relaxed);
        if on {
            self.advertise();
        } else {
            if let Some(a) = self.advert.lock().unwrap().as_mut() {
                a.withdraw();
            }
            self.cancel_pairing();
            for c in self.conns.lock().unwrap().values() {
                let _ = c.out.send(Frame::new(t::PAUSED, serde_json::json!({})));
            }
        }
        let _ = self.events.send(LinkEvent::Changed);
        Ok(())
    }

    pub fn start_pairing(&self) {
        *self.pairing.lock().unwrap() = Some(pairing::Pairing::new());
        let _ = self.events.send(LinkEvent::Changed);
    }

    pub fn cancel_pairing(&self) {
        let had = self.pairing.lock().unwrap().take().is_some();
        if had {
            let _ = self.events.send(LinkEvent::Changed);
        }
    }

    /// Delete a phone, tell it `revoked` if it is online, and close its link.
    pub fn forget(&self, device_id: &str) -> anyhow::Result<()> {
        self.store.remove_device(device_id)?;
        for c in self
            .conns
            .lock()
            .unwrap()
            .values()
            .filter(|c| c.device_id == device_id)
        {
            let _ = c.out.send(Frame::new(t::REVOKED, serde_json::json!({})));
        }
        let _ = self.events.send(LinkEvent::Changed);
        Ok(())
    }

    /// Send a frame to every live link of a device; false if it is offline.
    pub fn send(&self, device_id: &str, frame: Frame) -> bool {
        let conns = self.conns.lock().unwrap();
        let mut sent = false;
        for c in conns.values().filter(|c| c.device_id == device_id) {
            sent |= c.out.send(frame.clone()).is_ok();
        }
        sent
    }

    pub fn pair_uri(&self, token: &[u8; 32]) -> String {
        let addrs: Vec<String> = lan_addresses().iter().map(|a| a.to_string()).collect();
        format!(
            "relay://pair?v={PROTOCOL_VERSION}&id={}&n={}&k={}&t={}&a={}&p={}",
            self.host_id,
            pairing::pct(&self.name()),
            self.pk_b64(),
            b64(token),
            addrs.join(","),
            self.port
        )
    }

    pub fn snapshot(&self) -> Snapshot {
        let online: HashMap<String, String> = self
            .conns
            .lock()
            .unwrap()
            .values()
            .map(|c| (c.device_id.clone(), c.os.clone()))
            .collect();
        let devices = self
            .store
            .devices()
            .unwrap_or_default()
            .into_iter()
            .map(|d| DeviceView {
                online: online.contains_key(&d.id),
                os: online.get(&d.id).cloned().unwrap_or_default(),
                fingerprint: fingerprint(&d.static_pk),
                id: d.id,
                name: d.name,
                last_seen: d.last_seen,
            })
            .collect();
        let pairing = self
            .pairing
            .lock()
            .unwrap()
            .as_ref()
            .filter(|p| p.live())
            .map(|p| PairingView {
                code: p.code.clone(),
                uri: self.pair_uri(&p.token),
                expires_in: p.left(),
                failures: p.failures,
            });
        Snapshot {
            host_name: self.name(),
            fingerprint: fingerprint(self.keys.public.as_bytes()),
            port: self.port,
            enabled: self.enabled(),
            addresses: lan_addresses(),
            devices,
            pairing,
        }
    }

    pub(crate) fn register(&self, device_id: &str, os: &str, out: UnboundedSender<Frame>) -> u64 {
        let id = self.next_conn.fetch_add(1, Ordering::Relaxed);
        self.conns.lock().unwrap().insert(
            id,
            Conn {
                device_id: device_id.into(),
                os: os.into(),
                out,
            },
        );
        let _ = self.events.send(LinkEvent::Changed);
        id
    }

    pub(crate) fn unregister(&self, id: u64) {
        self.conns.lock().unwrap().remove(&id);
        let _ = self.events.send(LinkEvent::Changed);
    }

    pub(crate) fn caps(&self) -> Vec<String> {
        self.features.iter().map(|f| f.cap().to_string()).collect()
    }
}

#[cfg(test)]
mod e2e_tests;
