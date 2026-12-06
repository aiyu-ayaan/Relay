//! Single instance (doc 09 §2): the first `relay` listens on a Unix socket in
//! the runtime dir; a second launch connects, asks it to show, and exits.

use std::sync::mpsc::{Receiver, channel};

/// `Some(receiver of focus requests)` for the first instance, `None` when one already runs.
#[cfg(unix)]
pub fn claim(dev: bool) -> Option<Receiver<()>> {
    use std::io::{Read, Write};
    use std::os::unix::net::{UnixListener, UnixStream};

    let dir = dirs::runtime_dir().unwrap_or_else(std::env::temp_dir);
    let path = dir.join(if dev { "relay-dev.sock" } else { "relay.sock" });
    if let Ok(mut s) = UnixStream::connect(&path) {
        let _ = s.write_all(b"show");
        return None;
    }
    // Nobody answered: a stale socket from a crash. Replace it.
    let _ = std::fs::remove_file(&path);
    let listener = match UnixListener::bind(&path) {
        Ok(l) => l,
        Err(e) => {
            tracing::warn!("single-instance socket unavailable: {e}");
            let (_tx, rx) = channel();
            return Some(rx);
        }
    };
    let (tx, rx) = channel();
    std::thread::spawn(move || {
        for mut s in listener.incoming().flatten() {
            let mut buf = [0u8; 4];
            // Only a local process of this user can reach the socket; it can only ask for focus.
            if s.read_exact(&mut buf).is_ok() && &buf == b"show" && tx.send(()).is_err() {
                break;
            }
        }
    });
    Some(rx)
}

// shortcut: Windows has no single-instance guard yet; add a named pipe with the Windows port.
#[cfg(not(unix))]
pub fn claim(_dev: bool) -> Option<Receiver<()>> {
    let (_tx, rx) = channel();
    Some(rx)
}
