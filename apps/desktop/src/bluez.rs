//! The Bluetooth link to the phone for calls, through BlueZ on the system bus (doc 06 §4, doc 07 §4).
//!
//! Relay wants the phone only as a hands-free audio gateway (HFP AG). It connects that profile alone, never
//! `Device1.Connect()` (which brings up every profile), and drops A2DP from phones, so Instagram or YouTube on
//! the phone keep playing on the phone instead of the computer's speakers.
//!
//! *verify* (S1): not yet run against a real phone (the emulator has no Bluetooth). Some phones retry A2DP after
//! it is dropped; the watcher drops it again each time the transport comes back.

#[cfg(target_os = "linux")]
mod imp {
    use zbus::blocking::fdo::ObjectManagerProxy;
    use zbus::blocking::{Connection, Proxy};
    use zbus::zvariant::OwnedObjectPath;

    const BLUEZ: &str = "org.bluez";
    const ADAPTER: &str = "org.bluez.Adapter1";
    const DEVICE: &str = "org.bluez.Device1";
    const TRANSPORT: &str = "org.bluez.MediaTransport1";
    /// Hands-Free Audio Gateway: the phone's side of a call.
    const HFP_AG: &str = "0000111f-0000-1000-8000-00805f9b34fb";
    /// A2DP Source: the phone streaming media to this computer.
    const A2DP_SOURCE: &str = "0000110a-0000-1000-8000-00805f9b34fb";
    /// A2DP Sink: BlueZ may label a transport with this computer's own endpoint instead of the phone's.
    const A2DP_SINK: &str = "0000110b-0000-1000-8000-00805f9b34fb";
    /// Seconds the adapter stays discoverable for guided bonding (doc 06 §4).
    const DISCOVERABLE_S: u32 = 120;

    fn bus() -> Result<Connection, String> {
        Connection::system().map_err(|e| e.to_string())
    }

    fn proxy(
        c: &Connection,
        path: &OwnedObjectPath,
        iface: &'static str,
    ) -> zbus::Result<Proxy<'static>> {
        Proxy::new(c, BLUEZ, path.clone(), iface)
    }

    fn manager(c: &Connection) -> zbus::Result<ObjectManagerProxy<'static>> {
        ObjectManagerProxy::builder(c)
            .destination(BLUEZ)?
            .path("/")?
            .build()
    }

    /// Object paths that have `iface`.
    fn with(c: &Connection, iface: &str) -> Vec<OwnedObjectPath> {
        manager(c)
            .ok()
            .and_then(|m| m.get_managed_objects().ok())
            .map(|o| {
                o.into_iter()
                    .filter(|(_, i)| i.keys().any(|k| k.as_str() == iface))
                    .map(|(p, _)| p)
                    .collect()
            })
            .unwrap_or_default()
    }

    fn uuids(d: &Proxy) -> Vec<String> {
        d.get_property::<Vec<String>>("UUIDs").unwrap_or_default()
    }

    fn is_phone(d: &Proxy) -> bool {
        d.get_property::<bool>("Paired").unwrap_or(false) && uuids(d).iter().any(|u| u == HFP_AG)
    }

    /// This computer's Bluetooth address and name, for `calls.bt`.
    pub fn adapter() -> Option<(String, String)> {
        let c = bus().ok()?;
        let path = with(&c, ADAPTER).into_iter().next()?;
        let a = proxy(&c, &path, ADAPTER).ok()?;
        let addr: String = a.get_property("Address").ok()?;
        let alias: String = a.get_property("Alias").unwrap_or_default();
        Some((addr, alias))
    }

    /// Lets the phone bond: pairable and discoverable for two minutes. The OS prompts on both sides stay in charge
    /// of the numeric comparison; Relay never confirms it.
    pub fn make_pairable() -> Result<(), String> {
        let c = bus()?;
        let path = with(&c, ADAPTER)
            .into_iter()
            .next()
            .ok_or("no Bluetooth adapter")?;
        let a = proxy(&c, &path, ADAPTER).map_err(|e| e.to_string())?;
        let _ = a.set_property("Powered", true);
        let _ = a.set_property("Pairable", true);
        let _ = a.set_property("DiscoverableTimeout", DISCOVERABLE_S);
        a.set_property("Discoverable", true)
            .map_err(|e| e.to_string())
    }

    /// Connects hands-free only to the bonded phone called `name` (its Bluetooth name), or to the only bonded phone.
    pub fn connect_phone(name: &str) -> Result<(), String> {
        let c = bus()?;
        let phones: Vec<_> = with(&c, DEVICE)
            .into_iter()
            .filter_map(|p| proxy(&c, &p, DEVICE).ok())
            .filter(is_phone)
            .collect();
        let named = |d: &&Proxy| {
            !name.is_empty()
                && [
                    d.get_property::<String>("Alias"),
                    d.get_property::<String>("Name"),
                ]
                .into_iter()
                .flatten()
                .any(|n| n == name)
        };
        let d = match phones.iter().find(named) {
            Some(d) => d,
            None if phones.len() == 1 => &phones[0],
            None => return Err("phone not bonded with this computer".into()),
        };
        d.call_method("ConnectProfile", &(HFP_AG,))
            .map_err(|e| e.to_string())?;
        // The phone may bring A2DP up along with HFP; the watcher catches it, this covers a watcher that is down.
        let _ = d.call_method("DisconnectProfile", &(A2DP_SOURCE,));
        Ok(())
    }

    /// Drops A2DP from a phone whenever its media transport appears, so only call audio reaches this computer.
    pub fn watch_media() {
        std::thread::spawn(|| {
            let Ok(c) = bus() else { return };
            let Ok(m) = manager(&c) else { return };
            let Ok(added) = m.receive_interfaces_added() else {
                return;
            };
            for path in with(&c, TRANSPORT) {
                drop_media(&c, &path);
            }
            for sig in added {
                if let Ok(args) = sig.args()
                    && args
                        .interfaces_and_properties
                        .keys()
                        .any(|k| k.as_str() == TRANSPORT)
                {
                    drop_media(&c, &args.object_path.into());
                }
            }
        });
    }

    fn drop_media(c: &Connection, transport: &OwnedObjectPath) {
        let Ok(t) = proxy(c, transport, TRANSPORT) else {
            return;
        };
        // Either label means media streaming from a phone; phones are never A2DP sinks themselves.
        let uuid = t.get_property::<String>("UUID").unwrap_or_default();
        if uuid != A2DP_SOURCE && uuid != A2DP_SINK {
            return;
        }
        let Ok(dev) = t.get_property::<OwnedObjectPath>("Device") else {
            return;
        };
        let Ok(d) = proxy(c, &dev, DEVICE) else {
            return;
        };
        if is_phone(&d) {
            tracing::info!("phone media stays on the phone: dropping A2DP");
            let _ = d.call_method("DisconnectProfile", &(A2DP_SOURCE,));
        }
    }
}

#[cfg(target_os = "linux")]
pub use imp::{adapter, connect_phone, make_pairable, watch_media};

// shortcut: Windows HFP waits on spike S2; until then there is no Bluetooth side there.
#[cfg(not(target_os = "linux"))]
pub fn adapter() -> Option<(String, String)> {
    None
}

#[cfg(not(target_os = "linux"))]
pub fn make_pairable() -> Result<(), String> {
    Err("not supported".into())
}

#[cfg(not(target_os = "linux"))]
pub fn connect_phone(_: &str) -> Result<(), String> {
    Err("not supported".into())
}

#[cfg(not(target_os = "linux"))]
pub fn watch_media() {}
