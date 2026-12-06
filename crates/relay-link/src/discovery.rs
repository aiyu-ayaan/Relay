//! LAN addresses and mDNS advertising (doc 05 §1), from Switchboard `discovery.rs`.

use std::net::IpAddr;

use mdns_sd::{ServiceDaemon, ServiceInfo};
use relay_core::protocol::{MDNS_SERVICE, PROTOCOL_VERSION};

const VIRTUAL: [&str; 8] = [
    "docker",
    "br-",
    "veth",
    "virbr",
    "vmnet",
    "vboxnet",
    "tailscale",
    "zt",
];

/// IPv4 LAN addresses, private ranges first. Virtual bridges are skipped; a phone can never reach them.
pub fn lan_addresses() -> Vec<IpAddr> {
    let mut v: Vec<(u8, IpAddr)> = if_addrs::get_if_addrs()
        .unwrap_or_default()
        .into_iter()
        .filter(|i| !i.is_loopback() && !VIRTUAL.iter().any(|p| i.name.starts_with(p)))
        .filter_map(|i| match i.ip() {
            IpAddr::V4(a) if !a.is_link_local() => {
                Some((if a.is_private() { 0 } else { 1 }, IpAddr::V4(a)))
            }
            _ => None,
        })
        .collect();
    v.sort();
    v.dedup();
    v.into_iter().map(|(_, a)| a).collect()
}

pub struct Advert {
    daemon: ServiceDaemon,
    fullname: Option<String>,
}

impl Advert {
    pub fn new() -> Option<Self> {
        match ServiceDaemon::new() {
            Ok(daemon) => Some(Self {
                daemon,
                fullname: None,
            }),
            Err(e) => {
                tracing::warn!("mDNS unavailable: {e}");
                None
            }
        }
    }

    /// (Re-)announces `_relay._tcp` with TXT `v`, `id`, `n`, `k`.
    pub fn publish(&mut self, host_id: &str, name: &str, pk: &str, port: u16) {
        self.withdraw();
        let addrs = lan_addresses();
        let v = PROTOCOL_VERSION.to_string();
        let props = [("v", v.as_str()), ("id", host_id), ("n", name), ("k", pk)];
        let host = format!(
            "relay-{}.local.",
            host_id.to_lowercase().replace(['_', '-'], "")
        );
        match ServiceInfo::new(MDNS_SERVICE, host_id, &host, &addrs[..], port, &props[..]) {
            Ok(info) => {
                let info = info.enable_addr_auto();
                self.fullname = Some(info.get_fullname().to_owned());
                if let Err(e) = self.daemon.register(info) {
                    tracing::warn!("mDNS register failed: {e}");
                }
            }
            Err(e) => tracing::warn!("mDNS service info: {e}"),
        }
    }

    pub fn withdraw(&mut self) {
        if let Some(old) = self.fullname.take() {
            let _ = self.daemon.unregister(&old);
        }
    }
}
