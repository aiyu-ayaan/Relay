//! Bluetooth HFP call audio through PipeWire's Telephony D-Bus service (doc 07 §2).
//! The phone is the audio gateway, this computer the hands-free unit; audio goes
//! over Bluetooth SCO only (hard rule 1).
//!
//! `Call1` objects are watched and merged with the phone's `calls.state` (doc 07 §4).
//!
//! *verify* (S1): written against `README-Telephony.md` (PipeWire 1.4) and not yet
//! run on real hardware: this machine has PipeWire 1.0 and the emulator has no Bluetooth.

#[cfg(target_os = "linux")]
mod imp {
    use zbus::fdo::ObjectManagerProxy;
    use zbus::zvariant::OwnedObjectPath;
    use zbus::{Connection, Proxy};

    const SERVICE: &str = "org.pipewire.Telephony";
    const ROOT: &str = "/org/pipewire/Telephony";
    const AG: &str = "org.pipewire.Telephony.AudioGateway1";
    const TRANSPORT: &str = "org.pipewire.Telephony.AudioGatewayTransport1";
    const CALL: &str = "org.pipewire.Telephony.Call1";

    async fn objects(conn: &Connection) -> zbus::Result<Vec<(OwnedObjectPath, Vec<String>)>> {
        let om = ObjectManagerProxy::builder(conn)
            .destination(SERVICE)?
            .path(ROOT)?
            .build()
            .await?;
        Ok(om
            .get_managed_objects()
            .await?
            .into_iter()
            .map(|(path, ifaces)| (path, ifaces.into_keys().map(|i| i.to_string()).collect()))
            .collect())
    }

    async fn proxy(
        conn: &Connection,
        path: &OwnedObjectPath,
        iface: &'static str,
    ) -> zbus::Result<Proxy<'static>> {
        Proxy::new(conn, SERVICE, path.clone(), iface).await
    }

    /// Whether a phone is connected as a Bluetooth audio gateway. Also sets `RejectSCO`
    /// on every transport, so calls stay on the phone until the user asks for them here.
    pub fn ready() -> bool {
        zbus::block_on(async {
            let Ok(conn) = Connection::session().await else {
                return false;
            };
            let Ok(objs) = objects(&conn).await else {
                return false;
            };
            for (path, _) in objs
                .iter()
                .filter(|(_, i)| i.iter().any(|i| i == TRANSPORT))
            {
                if let Ok(t) = proxy(&conn, path, TRANSPORT).await {
                    let _ = t.set_property("RejectSCO", true).await;
                }
            }
            objs.iter().any(|(_, i)| i.iter().any(|i| i == AG))
        })
    }

    /// Moves the phone's call audio to this computer: opens SCO, then answers a ringing call.
    pub fn continue_here() -> Result<(), String> {
        zbus::block_on(async {
            let conn = Connection::session().await.map_err(|e| e.to_string())?;
            let objs = objects(&conn).await.map_err(|e| e.to_string())?;
            let transport = objs
                .iter()
                .find(|(_, i)| i.iter().any(|i| i == TRANSPORT))
                .ok_or("no Bluetooth phone")?;
            let t = proxy(&conn, &transport.0, TRANSPORT)
                .await
                .map_err(|e| e.to_string())?;
            let _ = t.set_property("RejectSCO", false).await;
            t.call_method("Activate", &())
                .await
                .map_err(|e| e.to_string())?;
            for (path, _) in objs.iter().filter(|(_, i)| i.iter().any(|i| i == CALL)) {
                let c = proxy(&conn, path, CALL).await.map_err(|e| e.to_string())?;
                let state: String = c.get_property("State").await.unwrap_or_default();
                if state == "incoming" {
                    c.call_method("Answer", &())
                        .await
                        .map_err(|e| e.to_string())?;
                }
            }
            Ok(())
        })
    }

    /// Calls `on_change` with every `Call1` the Telephony service holds, at start and after
    /// each change it signals (objects added or removed, properties, the service coming or going).
    /// Signals only: an idle machine, or one without PipeWire Telephony, does no work.
    pub fn watch_calls(on_change: impl Fn(Vec<relay_feature_calls::LocalCall>) + Send + 'static) {
        let (tx, rx) = std::sync::mpsc::channel::<()>();
        let _ = std::thread::Builder::new()
            .name("telephony-signals".into())
            .spawn(move || {
                if let Err(e) = signals(&tx) {
                    tracing::warn!("call watcher stopped: {e}");
                }
            });
        let _ = std::thread::Builder::new()
            .name("telephony".into())
            .spawn(move || {
                let Ok(conn) = zbus::blocking::Connection::session() else {
                    return;
                };
                on_change(calls(&conn));
                while rx.recv().is_ok() {
                    while rx
                        .recv_timeout(std::time::Duration::from_millis(100))
                        .is_ok()
                    {}
                    on_change(calls(&conn));
                }
            });
    }

    fn signals(tx: &std::sync::mpsc::Sender<()>) -> zbus::Result<()> {
        use zbus::blocking::{MessageIterator, fdo::DBusProxy};
        use zbus::{MatchRule, message::Type};
        let conn = zbus::blocking::Connection::session()?;
        let dbus = DBusProxy::new(&conn)?;
        let signal = || MatchRule::builder().msg_type(Type::Signal);
        let rules = [
            signal()
                .interface("org.freedesktop.DBus")?
                .member("NameOwnerChanged")?
                .arg(0, SERVICE)?
                .build(),
            signal()
                .sender(SERVICE)?
                .interface("org.freedesktop.DBus.ObjectManager")?
                .build(),
            signal()
                .sender(SERVICE)?
                .interface("org.freedesktop.DBus.Properties")?
                .member("PropertiesChanged")?
                .build(),
        ];
        for r in rules {
            dbus.add_match_rule(r)?;
        }
        for m in MessageIterator::from(&conn) {
            if m?.message_type() == Type::Signal && tx.send(()).is_err() {
                break;
            }
        }
        Ok(())
    }

    fn calls(conn: &zbus::blocking::Connection) -> Vec<relay_feature_calls::LocalCall> {
        use zbus::zvariant::Value as V;
        let objects = zbus::blocking::fdo::ObjectManagerProxy::builder(conn)
            .destination(SERVICE)
            .and_then(|b| b.path(ROOT))
            .and_then(|b| b.build())
            .and_then(|om| om.get_managed_objects().map_err(zbus::Error::from));
        let Ok(objects) = objects else {
            return Vec::new();
        };
        objects
            .values()
            .filter_map(|ifaces| ifaces.iter().find(|(i, _)| i.as_str() == CALL))
            .map(|(_, props)| {
                let text = |k: &str| match props.get(k).map(|v| &**v) {
                    Some(V::Str(s)) => s.to_string(),
                    _ => String::new(),
                };
                relay_feature_calls::LocalCall {
                    state: text("State"),
                    number: text("LineIdentification"),
                    name: text("Name"),
                }
            })
            .collect()
    }
}

#[cfg(target_os = "linux")]
pub use imp::{continue_here, ready, watch_calls};

#[cfg(not(target_os = "linux"))]
pub fn watch_calls(_: impl Fn(Vec<relay_feature_calls::LocalCall>) + Send + 'static) {}

// shortcut: Windows HFP waits on spike S2; until then calls stay on the phone there.
#[cfg(not(target_os = "linux"))]
pub fn ready() -> bool {
    false
}

#[cfg(not(target_os = "linux"))]
pub fn continue_here() -> Result<(), String> {
    Err("not supported".into())
}
