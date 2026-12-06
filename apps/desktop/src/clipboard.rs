//! The computer's clipboard as text (doc 09 §4): one long-lived handle, because
//! on X11 and Wayland copied text stays available only while its owner lives,
//! and a watcher that wakes only when the clipboard changes.

use std::sync::Mutex;

static CLIP: Mutex<Option<arboard::Clipboard>> = Mutex::new(None);
/// The last text that crossed the link either way, so a change Relay made itself is not sent back.
static LAST: Mutex<String> = Mutex::new(String::new());

fn with<T>(f: impl FnOnce(&mut arboard::Clipboard) -> Result<T, arboard::Error>) -> Option<T> {
    let mut g = CLIP.lock().unwrap();
    if g.is_none() {
        *g = arboard::Clipboard::new()
            .inspect_err(|e| tracing::warn!("clipboard unavailable: {e}"))
            .ok();
    }
    f(g.as_mut()?).ok()
}

/// Text from the phone: put it on this computer's clipboard.
pub fn set(text: &str) {
    *LAST.lock().unwrap() = text.to_owned();
    with(|c| c.set_text(text.to_owned()));
}

/// The clipboard's text now, if any. Blocks briefly: call off the UI thread.
pub fn read() -> Option<String> {
    with(|c| c.get_text()).filter(|t| !t.is_empty())
}

/// The clipboard's text if it changed since it last crossed the link.
fn changed() -> Option<String> {
    let text = read()?;
    let mut last = LAST.lock().unwrap();
    (*last != text).then(|| {
        last.clone_from(&text);
        text
    })
}

/// Calls `on_change` from a background thread with each new clipboard text.
pub fn watch(on_change: impl Fn(String) + Send + 'static) {
    std::thread::Builder::new()
        .name("clipboard".into())
        .spawn(move || {
            // Whatever is on the clipboard at start was not copied for the phone.
            if let Some(t) = read() {
                *LAST.lock().unwrap() = t;
            }
            if let Err(e) = wait_loop(&|| {
                if let Some(t) = changed() {
                    on_change(t);
                }
            }) {
                tracing::warn!("clipboard watcher stopped: {e}");
            }
        })
        .ok();
}

/// X11, and Wayland desktops through XWayland, which mirror the clipboard to X11.
#[cfg(target_os = "linux")]
fn wait_loop(tick: &dyn Fn()) -> Result<(), Box<dyn std::error::Error>> {
    use x11rb::connection::Connection;
    use x11rb::protocol::Event;
    use x11rb::protocol::xfixes::{ConnectionExt as _, SelectionEventMask};
    use x11rb::protocol::xproto::ConnectionExt as _;

    let (conn, screen) = x11rb::connect(None)?;
    conn.xfixes_query_version(5, 0)?.reply()?;
    let root = conn.setup().roots[screen].root;
    let clipboard = conn.intern_atom(false, b"CLIPBOARD")?.reply()?.atom;
    conn.xfixes_select_selection_input(root, clipboard, SelectionEventMask::SET_SELECTION_OWNER)?;
    conn.flush()?;
    loop {
        if let Event::XfixesSelectionNotify(_) = conn.wait_for_event()? {
            tick();
        }
    }
}

// shortcut: polls the clipboard sequence number (a cheap counter, no IPC) each second;
// switch to AddClipboardFormatListener if Windows idle CPU shows it.
#[cfg(windows)]
fn wait_loop(tick: &dyn Fn()) -> Result<(), Box<dyn std::error::Error>> {
    use windows_sys::Win32::System::DataExchange::GetClipboardSequenceNumber;
    let mut seen = unsafe { GetClipboardSequenceNumber() };
    loop {
        std::thread::sleep(std::time::Duration::from_secs(1));
        let now = unsafe { GetClipboardSequenceNumber() };
        if now != seen {
            seen = now;
            tick();
        }
    }
}

#[cfg(not(any(target_os = "linux", windows)))]
fn wait_loop(_: &dyn Fn()) -> Result<(), Box<dyn std::error::Error>> {
    Err("no clipboard watcher on this platform".into())
}
