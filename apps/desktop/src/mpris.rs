//! Pause this computer's media while the phone has a call, and resume only the
//! players Relay paused (hard rule 5, doc 07 §5). Linux: MPRIS over the session bus.

/// Pauses every MPRIS player that is playing; returns their bus names.
#[cfg(target_os = "linux")]
pub fn pause_playing() -> Vec<String> {
    zbus::block_on(async {
        let r: zbus::Result<Vec<String>> = async {
            let conn = zbus::Connection::session().await?;
            let dbus = zbus::fdo::DBusProxy::new(&conn).await?;
            let mut paused = Vec::new();
            for name in dbus.list_names().await? {
                if !name.starts_with("org.mpris.MediaPlayer2.") {
                    continue;
                }
                let p = player(&conn, name.as_str()).await?;
                let status: String = p.get_property("PlaybackStatus").await.unwrap_or_default();
                if status == "Playing" && p.call_method("Pause", &()).await.is_ok() {
                    paused.push(name.to_string());
                }
            }
            Ok(paused)
        }
        .await;
        r.unwrap_or_else(|e| {
            tracing::warn!("could not pause media: {e}");
            Vec::new()
        })
    })
}

/// Resumes the given players if they are still paused (a player the user stopped stays stopped).
#[cfg(target_os = "linux")]
pub fn resume(names: Vec<String>) {
    zbus::block_on(async {
        let Ok(conn) = zbus::Connection::session().await else {
            return;
        };
        for name in names {
            let Ok(p) = player(&conn, &name).await else {
                continue;
            };
            let status: String = p.get_property("PlaybackStatus").await.unwrap_or_default();
            if status == "Paused" {
                let _ = p.call_method("Play", &()).await;
            }
        }
    })
}

#[cfg(target_os = "linux")]
async fn player<'a>(conn: &zbus::Connection, name: &'a str) -> zbus::Result<zbus::Proxy<'a>> {
    zbus::Proxy::new(
        conn,
        name.to_owned(),
        "/org/mpris/MediaPlayer2",
        "org.mpris.MediaPlayer2.Player",
    )
    .await
}

// shortcut: Windows (GSMTC) pause not done yet; calls simply don't pause media there. Add with the Windows backend.
#[cfg(not(target_os = "linux"))]
pub fn pause_playing() -> Vec<String> {
    Vec::new()
}

#[cfg(not(target_os = "linux"))]
pub fn resume(_: Vec<String>) {}
