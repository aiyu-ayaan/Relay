//! Desktop notifications (doc 09 §5): sends freedesktop notifications over the
//! session D-Bus off the main thread. All displayed text comes from Slint `@tr()`
//! (hard rule 7).

/// Fire-and-forget desktop notification; never blocks the UI thread.
pub fn send(app_name: String, summary: String, body: String, urgent: bool) {
    if summary.is_empty() && body.is_empty() {
        return;
    }
    #[cfg(target_os = "linux")]
    std::thread::spawn(move || {
        if let Err(e) = send_linux(&app_name, &summary, &body, urgent) {
            tracing::debug!("desktop notification skipped: {e}");
        }
    });
    #[cfg(not(target_os = "linux"))]
    {
        // shortcut: Windows WinRT toast lands with the Windows port.
        let _ = (app_name, summary, body, urgent);
    }
}

#[cfg(target_os = "linux")]
fn send_linux(app_name: &str, summary: &str, body: &str, urgent: bool) -> zbus::Result<()> {
    use std::collections::HashMap;
    use zbus::zvariant::Value;

    zbus::block_on(async {
        let conn = zbus::Connection::session().await?;
        let bus_name = zbus::names::BusName::try_from("org.freedesktop.Notifications")?;
        let has_daemon = zbus::fdo::DBusProxy::new(&conn)
            .await?
            .name_has_owner(bus_name)
            .await?;
        if !has_daemon {
            return Ok(());
        }
        let proxy = zbus::Proxy::new(
            &conn,
            "org.freedesktop.Notifications",
            "/org/freedesktop/Notifications",
            "org.freedesktop.Notifications",
        )
        .await?;
        let mut hints: HashMap<&str, Value<'_>> = HashMap::new();
        // Freedesktop urgency: 1 = normal, 2 = critical (low battery).
        let urgency: u8 = if urgent { 2 } else { 1 };
        hints.insert("urgency", Value::from(urgency));
        let actions: Vec<&str> = Vec::new();
        let _: u32 = proxy
            .call(
                "Notify",
                &(
                    app_name, 0u32, "relay", summary, body, actions, hints, -1i32,
                ),
            )
            .await?;
        Ok(())
    })
}
