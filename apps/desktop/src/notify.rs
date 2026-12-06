//! Desktop notifications (doc 09 §5): sends freedesktop notifications over the
//! session D-Bus on Linux, or WinRT toast notifications on Windows, off the
//! main thread. All displayed text comes from Slint `@tr()` (hard rule 7).

#[cfg(windows)]
const AUMID: &str = "com.aiyu.relay";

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
    #[cfg(windows)]
    std::thread::spawn(move || {
        let _ = app_name;
        if let Err(e) = send_windows(&summary, &body, urgent) {
            tracing::debug!("desktop notification skipped: {e}");
        }
    });
    #[cfg(not(any(target_os = "linux", windows)))]
    {
        let _ = (app_name, summary, body, urgent);
    }
}

#[cfg_attr(not(any(windows, target_os = "linux")), allow(dead_code))]
fn escape_xml(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for ch in s.chars() {
        match ch {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            '\'' => out.push_str("&apos;"),
            _ => out.push(ch),
        }
    }
    out
}

#[cfg_attr(not(windows), allow(dead_code))]
fn build_toast_xml(summary: &str, body: &str, urgent: bool) -> String {
    let attrs = if urgent { r#" duration="long""# } else { "" };
    let mut texts = String::new();
    if !summary.is_empty() {
        texts.push_str("<text>");
        texts.push_str(&escape_xml(summary));
        texts.push_str("</text>");
    }
    if !body.is_empty() {
        texts.push_str("<text>");
        texts.push_str(&escape_xml(body));
        texts.push_str("</text>");
    }
    format!(
        r#"<toast{attrs}><visual><binding template="ToastGeneric">{texts}</binding></visual></toast>"#
    )
}

#[cfg(windows)]
fn to_wide(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(std::iter::once(0)).collect()
}

#[cfg(windows)]
fn ensure_aumid_registered() {
    use std::sync::Once;
    use windows_sys::Win32::Foundation::ERROR_SUCCESS;
    use windows_sys::Win32::System::Registry::{
        HKEY, HKEY_CURRENT_USER, KEY_WRITE, REG_OPTION_NON_VOLATILE, REG_SZ, RegCloseKey,
        RegCreateKeyExW, RegSetValueExW,
    };

    static REGISTERED: Once = Once::new();
    REGISTERED.call_once(|| {
        let subkey = to_wide(r"Software\Classes\AppUserModelId\com.aiyu.relay");
        let mut hkey: HKEY = std::ptr::null_mut();
        let status = unsafe {
            RegCreateKeyExW(
                HKEY_CURRENT_USER,
                subkey.as_ptr(),
                0,
                std::ptr::null(),
                REG_OPTION_NON_VOLATILE,
                KEY_WRITE,
                std::ptr::null(),
                &mut hkey,
                std::ptr::null_mut(),
            )
        };
        if status != ERROR_SUCCESS {
            tracing::debug!("failed to register Relay AUMID key: error {status}");
            return;
        }
        for (name, value) in [("DisplayName", "Relay"), ("IconBackgroundColor", "7B4FD6")] {
            let name_w = to_wide(name);
            let value_w = to_wide(value);
            let bytes = (value_w.len() * std::mem::size_of::<u16>()) as u32;
            let res = unsafe {
                RegSetValueExW(
                    hkey,
                    name_w.as_ptr(),
                    0,
                    REG_SZ,
                    value_w.as_ptr().cast::<u8>(),
                    bytes,
                )
            };
            if res != ERROR_SUCCESS {
                tracing::debug!("failed to write Relay AUMID value {name}: error {res}");
            }
        }
        unsafe {
            RegCloseKey(hkey);
        }
    });
}

#[cfg(windows)]
fn send_windows(summary: &str, body: &str, urgent: bool) -> windows::core::Result<()> {
    use windows::Data::Xml::Dom::XmlDocument;
    use windows::UI::Notifications::{ToastNotification, ToastNotificationManager};
    use windows::core::HSTRING;

    ensure_aumid_registered();

    let xml = build_toast_xml(summary, body, urgent);
    let doc = XmlDocument::new()?;
    doc.LoadXml(&HSTRING::from(xml))?;
    let toast = ToastNotification::CreateToastNotification(&doc)?;
    let notifier = ToastNotificationManager::CreateToastNotifierWithId(&HSTRING::from(AUMID))?;
    notifier.Show(&toast)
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
                    app_name,
                    0u32,
                    "relay",
                    summary,
                    // The body may carry markup; phone text must not.
                    escape_xml(body).as_str(),
                    actions,
                    hints,
                    -1i32,
                ),
            )
            .await?;
        Ok(())
    })
}

#[cfg(test)]
mod tests {
    use super::build_toast_xml;

    #[test]
    fn toast_xml_escapes_special_chars_and_handles_urgency() {
        let xml = build_toast_xml("Aiyu's <Phone> & \"Tag\"", "5 < 10 & 'ok' > \"0\"", true);
        assert_eq!(
            xml,
            r#"<toast duration="long"><visual><binding template="ToastGeneric"><text>Aiyu&apos;s &lt;Phone&gt; &amp; &quot;Tag&quot;</text><text>5 &lt; 10 &amp; &apos;ok&apos; &gt; &quot;0&quot;</text></binding></visual></toast>"#
        );

        let normal = build_toast_xml("Ping", "Pixel", false);
        assert_eq!(
            normal,
            r#"<toast><visual><binding template="ToastGeneric"><text>Ping</text><text>Pixel</text></binding></visual></toast>"#
        );

        let summary_only = build_toast_xml("Only title", "", false);
        assert_eq!(
            summary_only,
            r#"<toast><visual><binding template="ToastGeneric"><text>Only title</text></binding></visual></toast>"#
        );
    }
}
