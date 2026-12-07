//! Desktop notifications (doc 09 §5): sends freedesktop notifications over the
//! session D-Bus on Linux, or WinRT toast notifications on Windows, off the
//! main thread. All displayed text comes from Slint `@tr()` (hard rule 7).

use std::sync::Arc;

#[cfg(windows)]
const AUMID: &str = "com.aiyu.relay";

/// Hard upper bound on decoded notification icon dimensions (pixels).
pub const MAX_ICON_DIM: u32 = 128;

/// Decoded RGBA8 notification icon ready for Slint and desktop popups.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct DecodedIcon {
    pub width: u32,
    pub height: u32,
    pub rgba: Vec<u8>,
}

/// Optional icon payload passed off the UI thread to desktop notification popups.
// Windows toasts don't show the phone app's icon yet, so only Linux reads the payload.
#[cfg_attr(not(target_os = "linux"), allow(dead_code))]
pub enum PopupIcon {
    Cached(Arc<DecodedIcon>),
    EncodedPng(String),
}

/// Safely decodes a bounded unpadded base64url PNG icon off the UI thread.
pub fn decode_png_icon(b64: &str) -> Option<DecodedIcon> {
    use image::{ImageFormat, ImageReader, Limits};
    if b64.is_empty() || b64.len() > relay_feature_notifications::MAX_ICON_B64 {
        return None;
    }
    let bytes = relay_core::unb64(b64)?;
    if bytes.len() > relay_feature_notifications::MAX_ICON_BYTES {
        return None;
    }
    let mut r = ImageReader::with_format(std::io::Cursor::new(bytes), ImageFormat::Png);
    let mut limits = Limits::default();
    limits.max_image_width = Some(MAX_ICON_DIM);
    limits.max_image_height = Some(MAX_ICON_DIM);
    limits.max_alloc = Some(1 << 20);
    r.limits(limits);
    let rgba = r.decode().ok()?.to_rgba8();
    let (width, height) = (rgba.width(), rgba.height());
    if width == 0 || height == 0 || width > MAX_ICON_DIM || height > MAX_ICON_DIM {
        return None;
    }
    Some(DecodedIcon {
        width,
        height,
        rgba: rgba.into_raw(),
    })
}

/// Fire-and-forget desktop notification; never blocks the UI thread.
pub fn send(app_name: String, summary: String, body: String, urgent: bool) {
    send_with_icon(app_name, summary, body, urgent, None);
}

/// Fire-and-forget desktop notification with an optional app icon.
pub fn send_with_icon(
    app_name: String,
    summary: String,
    body: String,
    urgent: bool,
    icon: Option<PopupIcon>,
) {
    if summary.is_empty() && body.is_empty() {
        return;
    }
    #[cfg(target_os = "linux")]
    std::thread::spawn(move || {
        let decoded = icon.and_then(|ic| match ic {
            PopupIcon::Cached(d) => Some(d),
            PopupIcon::EncodedPng(b64) => decode_png_icon(&b64).map(Arc::new),
        });
        if let Err(e) = send_linux(&app_name, &summary, &body, urgent, decoded.as_deref()) {
            tracing::debug!("desktop notification skipped: {e}");
        }
    });
    #[cfg(windows)]
    std::thread::spawn(move || {
        let _ = (app_name, icon);
        if let Err(e) = send_windows(&summary, &body, urgent) {
            tracing::debug!("desktop notification skipped: {e}");
        }
    });
    #[cfg(not(any(target_os = "linux", windows)))]
    {
        let _ = (app_name, summary, body, urgent, icon);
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
fn freedesktop_image_data(icon: &DecodedIcon) -> Option<zbus::zvariant::Value<'static>> {
    let w = i32::try_from(icon.width).ok()?;
    let h = i32::try_from(icon.height).ok()?;
    let stride = w.checked_mul(4)?;
    if icon.rgba.len() != (stride as usize).checked_mul(h as usize)? {
        return None;
    }
    Some(zbus::zvariant::Value::from((
        w,
        h,
        stride,
        true,
        8i32,
        4i32,
        icon.rgba.clone(),
    )))
}

#[cfg(target_os = "linux")]
fn send_linux(
    app_name: &str,
    summary: &str,
    body: &str,
    urgent: bool,
    icon: Option<&DecodedIcon>,
) -> zbus::Result<()> {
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
        if let Some(img) = icon.and_then(freedesktop_image_data) {
            hints.insert("image-data", img);
        }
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
    use super::{MAX_ICON_DIM, build_toast_xml, decode_png_icon};

    fn make_png_b64(width: u32, height: u32) -> String {
        use image::{ImageFormat, RgbaImage};
        let img = RgbaImage::from_pixel(width, height, image::Rgba([0x7B, 0x4F, 0xD6, 0xFF]));
        let mut out = std::io::Cursor::new(Vec::new());
        img.write_to(&mut out, ImageFormat::Png).unwrap();
        relay_core::b64(&out.into_inner())
    }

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

    #[test]
    fn png_icon_decode_enforces_bounds() {
        let b64 = make_png_b64(4, 4);
        let decoded = decode_png_icon(&b64).expect("valid 4x4 png");
        assert_eq!((decoded.width, decoded.height), (4, 4));
        assert_eq!(decoded.rgba.len(), 4 * 4 * 4);
        assert_eq!(&decoded.rgba[0..4], &[0x7B, 0x4F, 0xD6, 0xFF]);

        #[cfg(target_os = "linux")]
        assert!(super::freedesktop_image_data(&decoded).is_some());

        // Dimensions above MAX_ICON_DIM are rejected.
        let too_wide = make_png_b64(MAX_ICON_DIM + 1, 8);
        assert!(decode_png_icon(&too_wide).is_none());

        // Invalid payloads are rejected cleanly.
        assert!(decode_png_icon("").is_none());
        assert!(decode_png_icon("not-valid-base64!!!").is_none());
        assert!(decode_png_icon(&relay_core::b64(b"plain text")).is_none());
    }
}
