//! LAN addresses and mDNS advertising (doc 05 §1), from Switchboard `discovery.rs`.

use std::net::IpAddr;

use mdns_sd::{ServiceDaemon, ServiceInfo};
use relay_core::protocol::PROTOCOL_VERSION;

const LINUX_VIRTUAL_PREFIXES: [&str; 8] = [
    "docker",
    "br-",
    "veth",
    "virbr",
    "vmnet",
    "vboxnet",
    "tailscale",
    "zt",
];

const WINDOWS_VIRTUAL_NAMES: [&str; 7] = [
    "vethernet",
    "vmware",
    "virtualbox",
    "hyper-v",
    "wsl",
    "tailscale",
    "zerotier",
];

/// Returns `true` if the interface name matches a known virtual or tunnel adapter
/// on Linux or Windows that a phone on the LAN cannot reach.
pub fn is_virtual_interface(name: &str) -> bool {
    let lower = name.to_ascii_lowercase();
    LINUX_VIRTUAL_PREFIXES.iter().any(|p| lower.starts_with(p))
        || WINDOWS_VIRTUAL_NAMES.iter().any(|w| lower.contains(w))
}

/// IPv4 LAN addresses, private ranges first. Virtual bridges are skipped; a phone can never reach them.
pub fn lan_addresses() -> Vec<IpAddr> {
    let mut v: Vec<(u8, IpAddr)> = if_addrs::get_if_addrs()
        .unwrap_or_default()
        .into_iter()
        .filter(|i| !i.is_loopback() && !is_virtual_interface(&i.name))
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
    service: &'static str,
    fullname: Option<String>,
}

impl Advert {
    pub fn new(service: &'static str) -> Option<Self> {
        match ServiceDaemon::new() {
            Ok(daemon) => Some(Self {
                daemon,
                service,
                fullname: None,
            }),
            Err(e) => {
                tracing::warn!("mDNS unavailable: {e}");
                None
            }
        }
    }

    /// (Re-)announces the service type (`_relay._tcp`, dev `_relaydev._tcp`) with TXT `v`, `id`, `n`, `k`.
    pub fn publish(&mut self, host_id: &str, name: &str, pk: &str, port: u16) {
        self.withdraw();
        let addrs = lan_addresses();
        let v = PROTOCOL_VERSION.to_string();
        let props = [("v", v.as_str()), ("id", host_id), ("n", name), ("k", pk)];
        let host = format!(
            "relay-{}.local.",
            host_id.to_lowercase().replace(['_', '-'], "")
        );
        match ServiceInfo::new(self.service, host_id, &host, &addrs[..], port, &props[..]) {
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn filters_linux_virtual_interfaces() {
        for name in [
            "docker0",
            "br-9e8a7b6c5d4e",
            "veth1a2b3c",
            "virbr0",
            "vmnet1",
            "vmnet8",
            "vboxnet0",
            "tailscale0",
            "zt1234abcd",
        ] {
            assert!(is_virtual_interface(name), "expected virtual: {name}");
        }
    }

    #[test]
    fn filters_windows_virtual_adapters_case_insensitively() {
        for name in [
            "vEthernet (Default Switch)",
            "vEthernet (WSL)",
            "VETHERNET (WSL (Hyper-V firewall))",
            "VMware Network Adapter VMnet1",
            "VirtualBox Host-Only Network",
            "Microsoft Hyper-V Network Adapter",
            "WSL",
            "Tailscale",
            "TAILSCALE Tunnel",
            "ZeroTier One [8056c2e21c000001]",
            "zerotier virtual port",
        ] {
            assert!(is_virtual_interface(name), "expected virtual: {name}");
        }
    }

    #[test]
    fn keeps_real_physical_adapters() {
        for name in [
            "Ethernet",
            "Ethernet 2",
            "Wi-Fi",
            "enp0s3",
            "wlan0",
            "eth0",
            "wlp2s0",
            "Local Area Connection",
        ] {
            assert!(!is_virtual_interface(name), "expected real: {name}");
        }
    }
}
