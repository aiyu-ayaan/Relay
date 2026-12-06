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
            if let Err(e) = wait_loop(&|secret| {
                // A password manager marked this copy as secret: it stays on this computer.
                // Remember it, so a clipboard manager re-owning the same text unhinted is not sent either.
                if secret {
                    if let Some(t) = read() {
                        *LAST.lock().unwrap() = t;
                    }
                    return;
                }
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
/// `tick(secret)`: `secret` when the owner offers `x-kde-passwordManagerHint` (KeePassXC, KWallet).
#[cfg(target_os = "linux")]
fn wait_loop(tick: &dyn Fn(bool)) -> Result<(), Box<dyn std::error::Error>> {
    use x11rb::connection::Connection;
    use x11rb::protocol::Event;
    use x11rb::protocol::xfixes::{ConnectionExt as _, SelectionEventMask};
    use x11rb::protocol::xproto::{AtomEnum, ConnectionExt as _, CreateWindowAux, WindowClass};

    let (conn, screen) = x11rb::connect(None)?;
    conn.xfixes_query_version(5, 0)?.reply()?;
    let root = conn.setup().roots[screen].root;
    let atom = |name: &[u8]| -> Result<u32, Box<dyn std::error::Error>> {
        Ok(conn.intern_atom(false, name)?.reply()?.atom)
    };
    let (clipboard, targets, hint, prop) = (
        atom(b"CLIPBOARD")?,
        atom(b"TARGETS")?,
        atom(b"x-kde-passwordManagerHint")?,
        atom(b"RELAY_TARGETS")?,
    );
    // A hidden window to receive the owner's list of targets.
    let win = conn.generate_id()?;
    conn.create_window(
        0,
        win,
        root,
        0,
        0,
        1,
        1,
        0,
        WindowClass::INPUT_ONLY,
        0,
        &CreateWindowAux::new(),
    )?;
    conn.xfixes_select_selection_input(root, clipboard, SelectionEventMask::SET_SELECTION_OWNER)?;
    conn.flush()?;
    // A newer copy seen while waiting on the owner: check that one instead.
    let mut next: Option<u32> = None;
    loop {
        let time = match next.take() {
            Some(t) => t,
            None => match conn.wait_for_event()? {
                Event::XfixesSelectionNotify(e) => e.selection_timestamp,
                _ => continue,
            },
        };
        conn.convert_selection(win, clipboard, targets, prop, time)?;
        conn.flush()?;
        // The owner answers with SelectionNotify; give up on a silent owner after 300 ms.
        let deadline = std::time::Instant::now() + std::time::Duration::from_millis(300);
        let mut secret = false;
        while std::time::Instant::now() < deadline {
            match conn.poll_for_event()? {
                Some(Event::XfixesSelectionNotify(e)) => {
                    next = Some(e.selection_timestamp);
                    break;
                }
                // `time` tells this answer from a late one to an earlier request.
                Some(Event::SelectionNotify(n)) if n.requestor == win && n.time == time => {
                    if n.property == prop {
                        let r = conn
                            .get_property(true, win, prop, AtomEnum::ATOM, 0, 1024)?
                            .reply()?;
                        secret = r.value32().is_some_and(|mut a| a.any(|t| t == hint));
                    }
                    break;
                }
                Some(_) => {}
                None => std::thread::sleep(std::time::Duration::from_millis(5)),
            }
        }
        if next.is_some() {
            continue;
        }
        tick(secret);
    }
}

// shortcut: polls the clipboard sequence number (a cheap counter, no IPC) each second;
// switch to AddClipboardFormatListener if Windows idle CPU shows it.
#[cfg(windows)]
fn wait_loop(tick: &dyn Fn(bool)) -> Result<(), Box<dyn std::error::Error>> {
    use windows_sys::Win32::System::DataExchange::{
        GetClipboardSequenceNumber, IsClipboardFormatAvailable, RegisterClipboardFormatW,
    };
    // Password managers mark secret copies with this format (Windows clipboard history honours it too).
    let name: Vec<u16> = "ExcludeClipboardContentFromMonitorProcessing\0"
        .encode_utf16()
        .collect();
    let exclude = unsafe { RegisterClipboardFormatW(name.as_ptr()) };
    let mut seen = unsafe { GetClipboardSequenceNumber() };
    loop {
        std::thread::sleep(std::time::Duration::from_secs(1));
        let now = unsafe { GetClipboardSequenceNumber() };
        if now != seen {
            seen = now;
            tick(exclude != 0 && unsafe { IsClipboardFormatAvailable(exclude) } != 0);
        }
    }
}

#[cfg(not(any(target_os = "linux", windows)))]
fn wait_loop(_: &dyn Fn(bool)) -> Result<(), Box<dyn std::error::Error>> {
    Err("no clipboard watcher on this platform".into())
}
