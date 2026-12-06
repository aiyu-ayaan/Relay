//! Bluetooth HFP call audio through PipeWire's Telephony D-Bus service (doc 07 §2).
//! The phone is the audio gateway, this computer the hands-free unit; audio goes
//! over Bluetooth SCO only (hard rule 1).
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
}

#[cfg(target_os = "linux")]
pub use imp::{continue_here, ready};

// shortcut: Windows HFP waits on spike S2; until then calls stay on the phone there.
#[cfg(not(target_os = "linux"))]
pub fn ready() -> bool {
    false
}

#[cfg(not(target_os = "linux"))]
pub fn continue_here() -> Result<(), String> {
    Err("not supported".into())
}
