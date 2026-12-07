//! This computer's media players over MPRIS (Linux session bus): paused while the
//! phone has a call, resuming only the players Relay paused (hard rule 5, doc 07 §5),
//! and sent to the phone as `media.players`, which controls them with `media.cmd`.

/// A player a call changed, so only Relay's own change is undone afterwards (hard rule 5).
#[derive(Debug, Clone, PartialEq)]
#[cfg_attr(not(target_os = "linux"), allow(dead_code))]
pub enum Held {
    Paused(String),
    /// Volume lowered from `was` to `set`; restored only if it still reads `set`.
    Lowered {
        name: String,
        was: f64,
        set: f64,
    },
}

/// Volume a lowered player keeps during a call, as a share of its own volume.
#[cfg(target_os = "linux")]
const LOWER_TO: f64 = 0.2;

/// Pauses every MPRIS player that is playing, or with `lower` turns its volume down instead.
/// A player whose volume cannot be set (or ignores it) is paused, so a call is never drowned out.
#[cfg(target_os = "linux")]
pub fn hold_playing(lower: bool) -> Vec<Held> {
    zbus::block_on(async {
        let r: zbus::Result<Vec<Held>> = async {
            let conn = zbus::Connection::session().await?;
            let dbus = zbus::fdo::DBusProxy::new(&conn).await?;
            let mut held = Vec::new();
            for name in dbus.list_names().await? {
                if !name.starts_with("org.mpris.MediaPlayer2.") {
                    continue;
                }
                let p = player(&conn, name.as_str()).await?;
                let status: String = p.get_property("PlaybackStatus").await.unwrap_or_default();
                if status != "Playing" {
                    continue;
                }
                if lower
                    && let Ok(was) = p.get_property::<f64>("Volume").await
                    && was > 0.0
                {
                    let set = was * LOWER_TO;
                    if p.set_property("Volume", set).await.is_ok() {
                        if took(&p, set).await {
                            held.push(Held::Lowered {
                                name: name.to_string(),
                                was,
                                set,
                            });
                            continue;
                        }
                        let _ = p.set_property("Volume", was).await;
                    }
                }
                if p.call_method("Pause", &()).await.is_ok() {
                    held.push(Held::Paused(name.to_string()));
                }
            }
            Ok(held)
        }
        .await;
        r.unwrap_or_else(|e| {
            tracing::warn!("could not hold media: {e}");
            Vec::new()
        })
    })
}

/// Undoes [`hold_playing`]: plays players still paused, restores volumes the person did not change since.
#[cfg(target_os = "linux")]
pub fn resume(held: Vec<Held>) {
    zbus::block_on(async {
        let Ok(conn) = zbus::Connection::session().await else {
            return;
        };
        for h in held {
            let name = match &h {
                Held::Paused(n) | Held::Lowered { name: n, .. } => n.clone(),
            };
            let Ok(p) = player(&conn, &name).await else {
                continue;
            };
            match h {
                Held::Paused(_) => {
                    let status: String = p.get_property("PlaybackStatus").await.unwrap_or_default();
                    if status == "Paused" {
                        let _ = p.call_method("Play", &()).await;
                    }
                }
                Held::Lowered { was, set, .. } => {
                    let now: f64 = p.get_property("Volume").await.unwrap_or(-1.0);
                    if still_ours(now, set) {
                        let _ = p.set_property("Volume", was).await;
                    }
                }
            }
        }
    })
}

/// Players apply a volume asynchronously (VLC) or accept and ignore it (Chromium): poll for up to 300 ms.
#[cfg(target_os = "linux")]
async fn took(p: &zbus::Proxy<'_>, set: f64) -> bool {
    for _ in 0..6 {
        if still_ours(p.get_property::<f64>("Volume").await.unwrap_or(-1.0), set) {
            return true;
        }
        std::thread::sleep(std::time::Duration::from_millis(50));
    }
    false
}

/// True when a volume still reads what Relay set (players round what they are given).
#[cfg(target_os = "linux")]
fn still_ours(now: f64, set: f64) -> bool {
    (now - set).abs() < 0.02
}

#[cfg(target_os = "linux")]
async fn player<'a>(conn: &zbus::Connection, name: &'a str) -> zbus::Result<zbus::Proxy<'a>> {
    // Uncached: every read must see the player now, not a value from before a write.
    zbus::proxy::Builder::new(conn)
        .destination(name.to_owned())?
        .path("/org/mpris/MediaPlayer2")?
        .interface("org.mpris.MediaPlayer2.Player")?
        .cache_properties(zbus::proxy::CacheProperties::No)
        .build()
        .await
}

#[cfg(target_os = "linux")]
mod local {
    use std::collections::HashMap;
    use std::sync::Mutex;
    use std::time::Duration;

    use serde_json::{Value, json};
    use zbus::blocking::{Connection, MessageIterator, Proxy, fdo::DBusProxy, proxy::Builder};
    use zbus::proxy::CacheProperties;
    use zbus::zvariant::{OwnedValue, Value as V};

    const PREFIX: &str = "org.mpris.MediaPlayer2.";
    const PATH: &str = "/org/mpris/MediaPlayer2";
    const PLAYER: &str = "org.mpris.MediaPlayer2.Player";
    /// Raw JPEG that stays under the protocol's 256 KiB of base64.
    const MAX_ART: usize = 190 * 1024;

    /// Players last sent to the phone, by bus name, with their track id for seeking.
    /// The phone may control only these (its `media.cmd` names are untrusted).
    static SENT: Mutex<Option<HashMap<String, String>>> = Mutex::new(None);
    /// Encoded artwork by art URL, so a play/pause does not re-encode it.
    static ART: Mutex<Option<HashMap<String, String>>> = Mutex::new(None);
    /// Wakes the watcher; a command re-reads the players because some (VLC) send no `Seeked` for `SetPosition`.
    static WAKE: std::sync::OnceLock<std::sync::mpsc::Sender<()>> = std::sync::OnceLock::new();

    /// Calls `on_change` with every playing or paused player, at start and whenever
    /// MPRIS signals a change (debounced 200 ms). Signals only: no polling.
    pub fn watch(on_change: impl Fn(Vec<Value>) + Send + 'static) {
        let (tx, rx) = std::sync::mpsc::channel::<()>();
        let _ = WAKE.set(tx.clone());
        let _ = std::thread::Builder::new()
            .name("mpris-signals".into())
            .spawn(move || {
                if let Err(e) = signals(&tx) {
                    tracing::warn!("media watcher stopped: {e}");
                }
            });
        let _ = std::thread::Builder::new()
            .name("mpris".into())
            .spawn(move || {
                let Ok(conn) = Connection::session() else {
                    return;
                };
                on_change(snapshot(&conn));
                while rx.recv().is_ok() {
                    // A track change sends several signals: wait for them to settle.
                    while rx.recv_timeout(Duration::from_millis(200)).is_ok() {}
                    on_change(snapshot(&conn));
                }
            });
    }

    fn signals(tx: &std::sync::mpsc::Sender<()>) -> zbus::Result<()> {
        use zbus::{MatchRule, message::Type};
        let conn = Connection::session()?;
        let dbus = DBusProxy::new(&conn)?;
        let signal = || MatchRule::builder().msg_type(Type::Signal);
        let rules = [
            signal()
                .interface("org.freedesktop.DBus")?
                .member("NameOwnerChanged")?
                .arg0ns("org.mpris.MediaPlayer2")?
                .build(),
            signal()
                .path(PATH)?
                .interface("org.freedesktop.DBus.Properties")?
                .member("PropertiesChanged")?
                .build(),
            signal()
                .path(PATH)?
                .interface(PLAYER)?
                .member("Seeked")?
                .build(),
        ];
        for r in rules {
            dbus.add_match_rule(r)?;
        }
        for m in MessageIterator::from(&conn) {
            if m?.message_type() == zbus::message::Type::Signal && tx.send(()).is_err() {
                break;
            }
        }
        Ok(())
    }

    fn proxy<'a>(conn: &Connection, name: &'a str, iface: &'a str) -> zbus::Result<Proxy<'a>> {
        Builder::new(conn)
            .destination(name)?
            .path(PATH)?
            .interface(iface)?
            .cache_properties(CacheProperties::No)
            .build()
    }

    fn snapshot(conn: &Connection) -> Vec<Value> {
        let names = DBusProxy::new(conn)
            .ok()
            .and_then(|d| d.list_names().ok())
            .unwrap_or_default();
        let mut sent = HashMap::new();
        let players = names
            .iter()
            .filter(|n| n.starts_with(PREFIX))
            .filter_map(|n| read(conn, n.as_str(), &mut sent).ok().flatten())
            .collect();
        *SENT.lock().unwrap() = Some(sent);
        players
    }

    fn read(
        conn: &Connection,
        name: &str,
        sent: &mut HashMap<String, String>,
    ) -> zbus::Result<Option<Value>> {
        let p = proxy(conn, name, PLAYER)?;
        let status: String = p.get_property("PlaybackStatus")?;
        if status != "Playing" && status != "Paused" {
            return Ok(None);
        }
        let meta: HashMap<String, OwnedValue> = p.get_property("Metadata").unwrap_or_default();
        let get = |k: &str| meta.get(k).map(|v| &**v);
        let text = |k: &str| match get(k) {
            Some(V::Str(s)) => s.to_string(),
            // xesam:artist is a list of names.
            Some(V::Array(a)) => a
                .iter()
                .filter_map(|v| {
                    if let V::Str(s) = v {
                        Some(s.as_str())
                    } else {
                        None
                    }
                })
                .collect::<Vec<_>>()
                .join(", "),
            _ => String::new(),
        };
        let micros = |v: Option<&V>| match v {
            Some(V::I64(x)) => *x,
            Some(V::U64(x)) => *x as i64,
            Some(V::I32(x)) => *x as i64,
            Some(V::U32(x)) => *x as i64,
            _ => 0,
        };
        let track = match get("mpris:trackid") {
            Some(V::ObjectPath(o)) => o.to_string(),
            Some(V::Str(s)) => s.to_string(),
            _ => String::new(),
        };
        let len = micros(get("mpris:length")) / 1000;
        let pos = p.get_property::<i64>("Position").unwrap_or(0) / 1000;
        let rate = p.get_property::<f64>("Rate").unwrap_or(1.0);
        let flag = |k: &str| p.get_property::<bool>(k).unwrap_or(false);
        let identity = proxy(conn, name, "org.mpris.MediaPlayer2")
            .and_then(|m| m.get_property::<String>("Identity"))
            .unwrap_or_else(|_| name.trim_start_matches(PREFIX).to_string());
        let art_url = text("mpris:artUrl");
        let (art_id, art) = artwork(&art_url);
        sent.insert(name.to_string(), track);
        Ok(Some(json!({
            "id": name,
            "name": identity,
            "playing": status == "Playing",
            "title": text("xesam:title"),
            "artist": text("xesam:artist"),
            "album": text("xesam:album"),
            "pos": pos,
            "len": len,
            "rate": if status == "Playing" { rate } else { 0.0 },
            "canNext": flag("CanGoNext"),
            "canPrev": flag("CanGoPrevious"),
            "canSeek": flag("CanSeek"),
            "artId": art_id,
            "art": art,
        })))
    }

    /// `(artId, base64 JPEG ≤ 256 px)` for a local `file://` or public `http(s)` cover.
    /// A web cover is fetched on its own thread: until it lands the player goes without art,
    /// and the watcher sends the list again once it has it.
    fn artwork(url: &str) -> (String, String) {
        let web = url.starts_with("https://") || url.starts_with("http://");
        let path = url.strip_prefix("file://").map(unescape);
        if path.is_none() && !web {
            return (String::new(), String::new());
        }
        let mut cache = ART.lock().unwrap();
        let cache = cache.get_or_insert_with(HashMap::new);
        if let Some(b) = cache.get(url) {
            return if b.is_empty() {
                (String::new(), String::new())
            } else {
                (art_id(url), b.clone())
            };
        }
        if cache.len() >= 16 {
            cache.clear();
        }
        let Some(path) = path else {
            // Marked as known-empty now, so one cover is fetched once while it loads.
            cache.insert(url.to_string(), String::new());
            let url = url.to_string();
            let _ = std::thread::Builder::new()
                .name("cover-art".into())
                .spawn(move || {
                    let encoded = super::web_art::fetch(&url)
                        .and_then(|bytes| image::load_from_memory(&bytes).ok())
                        .and_then(encode)
                        .unwrap_or_default();
                    if encoded.is_empty() {
                        return;
                    }
                    ART.lock()
                        .unwrap()
                        .get_or_insert_with(HashMap::new)
                        .insert(url, encoded);
                    if let Some(w) = WAKE.get() {
                        let _ = w.send(());
                    }
                });
            return (String::new(), String::new());
        };
        let encoded = std::fs::metadata(&path)
            .ok()
            .filter(|m| m.is_file() && m.len() <= 16 << 20)
            .and_then(|_| image::open(&path).ok())
            .and_then(encode)
            .unwrap_or_default();
        cache.insert(url.to_string(), encoded.clone());
        if encoded.is_empty() {
            return (String::new(), String::new());
        }
        (art_id(url), encoded)
    }

    fn art_id(url: &str) -> String {
        use std::hash::{Hash, Hasher};
        let mut h = std::collections::hash_map::DefaultHasher::new();
        url.hash(&mut h);
        format!("{:016x}", h.finish())
    }

    /// A 256 px base64 JPEG that fits the protocol, or None.
    fn encode(img: image::DynamicImage) -> Option<String> {
        let mut out = Vec::new();
        img.thumbnail(256, 256)
            .to_rgb8()
            .write_with_encoder(image::codecs::jpeg::JpegEncoder::new_with_quality(
                &mut out, 80,
            ))
            .ok()?;
        (out.len() <= MAX_ART).then(|| relay_core::b64(&out))
    }

    /// Percent-decoding for `file://` paths (spaces arrive as `%20`).
    fn unescape(s: &str) -> std::path::PathBuf {
        let b = s.as_bytes();
        let mut out = Vec::with_capacity(b.len());
        let mut i = 0;
        while i < b.len() {
            let hex = |c: u8| (c as char).to_digit(16);
            if b[i] == b'%'
                && let (Some(h), Some(l)) = (
                    b.get(i + 1).and_then(|c| hex(*c)),
                    b.get(i + 2).and_then(|c| hex(*c)),
                )
            {
                out.push((h * 16 + l) as u8);
                i += 3;
            } else {
                out.push(b[i]);
                i += 1;
            }
        }
        use std::os::unix::ffi::OsStringExt;
        std::ffi::OsString::from_vec(out).into()
    }

    /// A `media.cmd` from the phone, already limited to known commands by the media crate.
    /// Runs only on a player this computer sent; call off the UI thread.
    pub fn command(name: &str, cmd: &str, value: Option<i64>) {
        let Some(track) = SENT
            .lock()
            .unwrap()
            .as_ref()
            .and_then(|s| s.get(name).cloned())
        else {
            tracing::debug!("media.cmd for a player that was not sent");
            return;
        };
        let r = Connection::session().and_then(|conn| {
            let p = proxy(&conn, name, PLAYER)?;
            match cmd {
                "play" => p.call_method("Play", &()),
                "pause" => p.call_method("Pause", &()),
                "next" => p.call_method("Next", &()),
                "prev" => p.call_method("Previous", &()),
                "seek" => {
                    let track = zbus::zvariant::ObjectPath::try_from(track.as_str())?;
                    p.call_method("SetPosition", &(track, value.unwrap_or(0).max(0) * 1000))
                }
                _ => return Ok(()),
            }
            .map(|_| ())
        });
        if let Err(e) = r {
            tracing::debug!("media.cmd {cmd} failed: {e}");
        }
        if let Some(w) = WAKE.get() {
            let _ = w.send(());
        }
    }

    #[cfg(test)]
    mod tests {
        #[test]
        fn unescapes_file_urls() {
            assert_eq!(
                super::unescape("/a%20b/c%2"),
                std::path::PathBuf::from("/a b/c%2")
            );
            assert_eq!(
                super::unescape("/%e2%9c%93"),
                std::path::PathBuf::from("/✓")
            );
        }
    }
}

#[cfg(target_os = "linux")]
pub use local::{command, watch};

/// Cover art from the web, public hosts only (hard rule 3): a player's art URL is
/// untrusted, so a page could otherwise point Relay at the router or a local service.
#[cfg(target_os = "linux")]
mod web_art {
    use std::io::Read;
    use std::net::{IpAddr, Ipv4Addr, SocketAddr, ToSocketAddrs};
    use std::time::Duration;

    const MAX_BYTES: u64 = 8 << 20;

    /// The image bytes at a public http(s) URL; no redirects, 5 s, at most 8 MiB.
    pub fn fetch(url: &str) -> Option<Vec<u8>> {
        // The resolver hands ureq only public addresses and ureq connects to exactly those,
        // so a second DNS answer (rebinding) never reaches a private one.
        let agent = ureq::AgentBuilder::new()
            .resolver(|netloc: &str| -> std::io::Result<Vec<SocketAddr>> {
                let public: Vec<SocketAddr> = netloc
                    .to_socket_addrs()?
                    .filter(|a| is_public(a.ip()))
                    .collect();
                if public.is_empty() {
                    return Err(std::io::Error::other("not a public host"));
                }
                Ok(public)
            })
            .redirects(0)
            .timeout(Duration::from_secs(5))
            .build();
        let r = agent
            .get(url)
            .call()
            .map_err(|e| tracing::debug!("cover art: {e}"))
            .ok()?;
        if r.status() != 200 {
            return None;
        }
        let mut bytes = Vec::new();
        r.into_reader()
            .take(MAX_BYTES + 1)
            .read_to_end(&mut bytes)
            .ok()?;
        (bytes.len() as u64 <= MAX_BYTES).then_some(bytes)
    }

    /// True only for globally routable unicast addresses.
    pub fn is_public(ip: IpAddr) -> bool {
        match ip {
            IpAddr::V4(v4) => public_v4(v4),
            IpAddr::V6(v6) => {
                // Mapped (::ffff:a.b.c.d) and NAT64 (64:ff9b::a.b.c.d) addresses reach IPv4.
                if let Some(v4) = v6.to_ipv4_mapped() {
                    return public_v4(v4);
                }
                let s = v6.segments();
                if s[0] == 0x64 && s[1] == 0xff9b && s[2..6] == [0; 4] {
                    let o = v6.octets();
                    return public_v4(Ipv4Addr::new(o[12], o[13], o[14], o[15]));
                }
                !(v6.is_loopback()
                    || v6.is_unspecified()
                    || v6.is_multicast()
                    || (s[0] & 0xfe00) == 0xfc00 // unique local fc00::/7
                    || (s[0] & 0xffc0) == 0xfe80 // link local fe80::/10
                    || (s[0] & 0xffc0) == 0xfec0 // old site local fec0::/10
                    || (s[0] == 0x2001 && s[1] == 0x0db8) // documentation
                    || s[..6] == [0; 6]) // ::/96 IPv4-compatible and other reserved
            }
        }
    }

    fn public_v4(ip: Ipv4Addr) -> bool {
        let o = ip.octets();
        !(ip.is_private()
            || ip.is_loopback()
            || ip.is_link_local()
            || ip.is_unspecified()
            || ip.is_broadcast()
            || ip.is_multicast()
            || ip.is_documentation()
            || o[0] == 0 // this network
            || (o[0] == 100 && (o[1] & 0xc0) == 64) // shared 100.64/10 (CGNAT)
            || (o[0] == 192 && o[1] == 0 && o[2] == 0) // IETF 192.0.0/24
            || (o[0] == 198 && (o[1] & 0xfe) == 18) // benchmarking 198.18/15
            || o[0] >= 240) // reserved
    }

    #[cfg(test)]
    mod tests {
        use super::is_public;

        #[test]
        fn refuses_private_and_special_addresses() {
            for bad in [
                "127.0.0.1",
                "10.1.2.3",
                "172.16.0.1",
                "192.168.1.1",
                "169.254.169.254",
                "100.64.0.1",
                "0.0.0.0",
                "255.255.255.255",
                "224.0.0.1",
                "198.18.0.1",
                "192.0.0.8",
                "240.0.0.1",
                "::1",
                "::",
                "fc00::1",
                "fd12::1",
                "fe80::1",
                "ff02::1",
                "::ffff:127.0.0.1",
                "::ffff:192.168.0.1",
                "64:ff9b::a00:1",
                "2001:db8::1",
                "::7f00:1",
            ] {
                assert!(!is_public(bad.parse().unwrap()), "{bad}");
            }
            for good in [
                "93.184.216.34",
                "8.8.8.8",
                "2606:4700::1111",
                "::ffff:8.8.8.8",
            ] {
                assert!(is_public(good.parse().unwrap()), "{good}");
            }
        }
    }
}

// shortcut: Windows (GSMTC) players are not sent to the phone yet; add with the Windows media backend.
#[cfg(not(target_os = "linux"))]
pub fn watch(_: impl Fn(Vec<serde_json::Value>) + Send + 'static) {}

#[cfg(not(target_os = "linux"))]
pub fn command(_: &str, _: &str, _: Option<i64>) {}

// shortcut: Windows (GSMTC) pause not done yet; calls simply don't pause media there. Add with the Windows backend.
#[cfg(not(target_os = "linux"))]
pub fn hold_playing(_: bool) -> Vec<Held> {
    Vec::new()
}

#[cfg(not(target_os = "linux"))]
pub fn resume(_: Vec<Held>) {}

#[cfg(all(test, target_os = "linux"))]
mod hold_tests {
    use super::*;

    #[test]
    fn restores_volume_only_while_it_reads_what_relay_set() {
        assert!(still_ours(0.2, 0.2));
        assert!(still_ours(0.19, 0.2)); // a player rounding to its own steps
        assert!(!still_ours(0.6, 0.2)); // the person turned it up during the call
        assert!(!still_ours(-1.0, 0.2)); // player gone or no Volume
    }
}
