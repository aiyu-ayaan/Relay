//! Single instance (doc 09 §2): the first `relay` listens on a Unix socket (or
//! Windows named pipe); a second launch connects, asks it to show, and exits.

use std::sync::mpsc::{Receiver, channel};

#[cfg_attr(not(windows), allow(dead_code))]
fn windows_pipe_name(dev: bool, user: Option<&str>) -> String {
    let sanitized: String = user
        .unwrap_or("")
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || c == '-' || c == '_' {
                c
            } else {
                '_'
            }
        })
        .collect();
    let suffix = if sanitized.is_empty() {
        "user"
    } else {
        sanitized.as_str()
    };
    let prefix = if dev {
        r"\\.\pipe\aiyu-relay-dev-"
    } else {
        r"\\.\pipe\aiyu-relay-"
    };
    format!("{prefix}{suffix}")
}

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

/// `Some(receiver of focus requests)` for the first instance, `None` when one already runs.
#[cfg(windows)]
pub fn claim(dev: bool) -> Option<Receiver<()>> {
    use windows_sys::Win32::Foundation::{
        CloseHandle, ERROR_PIPE_CONNECTED, GENERIC_WRITE, GetLastError, HANDLE,
        INVALID_HANDLE_VALUE,
    };
    use windows_sys::Win32::Storage::FileSystem::{
        CreateFileW, FILE_FLAG_FIRST_PIPE_INSTANCE, OPEN_EXISTING, PIPE_ACCESS_INBOUND, ReadFile,
        WriteFile,
    };
    use windows_sys::Win32::System::Pipes::{
        ConnectNamedPipe, CreateNamedPipeW, DisconnectNamedPipe, PIPE_READMODE_BYTE,
        PIPE_REJECT_REMOTE_CLIENTS, PIPE_TYPE_BYTE, PIPE_WAIT,
    };

    struct PipeHandle(HANDLE);
    // SAFETY: The pipe handle is exclusively owned by the background listener thread.
    unsafe impl Send for PipeHandle {}
    impl Drop for PipeHandle {
        fn drop(&mut self) {
            unsafe {
                CloseHandle(self.0);
            }
        }
    }

    let user = std::env::var("USERNAME")
        .ok()
        .or_else(|| std::env::var("USER").ok());
    let pipe_name = windows_pipe_name(dev, user.as_deref());
    let wide_name: Vec<u16> = pipe_name.encode_utf16().chain(std::iter::once(0)).collect();

    let client = unsafe {
        CreateFileW(
            wide_name.as_ptr(),
            GENERIC_WRITE,
            0,
            std::ptr::null(),
            OPEN_EXISTING,
            0,
            std::ptr::null_mut(),
        )
    };
    if client != INVALID_HANDLE_VALUE {
        let mut written: u32 = 0;
        let msg = b"show";
        unsafe {
            let _ = WriteFile(
                client,
                msg.as_ptr(),
                msg.len() as u32,
                &mut written,
                std::ptr::null_mut(),
            );
            CloseHandle(client);
        }
        return None;
    }

    let pipe = unsafe {
        CreateNamedPipeW(
            wide_name.as_ptr(),
            PIPE_ACCESS_INBOUND | FILE_FLAG_FIRST_PIPE_INSTANCE,
            PIPE_TYPE_BYTE | PIPE_READMODE_BYTE | PIPE_WAIT | PIPE_REJECT_REMOTE_CLIENTS,
            1,
            0,
            64,
            0,
            std::ptr::null(),
        )
    };
    if pipe == INVALID_HANDLE_VALUE {
        let err = unsafe { GetLastError() };
        tracing::warn!("single-instance pipe unavailable: error {err}");
        let (_tx, rx) = channel();
        return Some(rx);
    }

    let pipe = PipeHandle(pipe);
    let (tx, rx) = channel();
    std::thread::spawn(move || {
        let pipe = pipe;
        loop {
            let ok = unsafe { ConnectNamedPipe(pipe.0, std::ptr::null_mut()) };
            if ok == 0 {
                let err = unsafe { GetLastError() };
                if err != ERROR_PIPE_CONNECTED {
                    tracing::warn!("single-instance ConnectNamedPipe failed: error {err}");
                    break;
                }
            }
            let mut buf = [0u8; 4];
            let mut total = 0usize;
            while total < buf.len() {
                let mut read: u32 = 0;
                let ok = unsafe {
                    ReadFile(
                        pipe.0,
                        buf[total..].as_mut_ptr(),
                        (buf.len() - total) as u32,
                        &mut read,
                        std::ptr::null_mut(),
                    )
                };
                if ok == 0 || read == 0 {
                    break;
                }
                total += read as usize;
            }
            let should_break = total == buf.len() && &buf == b"show" && tx.send(()).is_err();
            unsafe {
                DisconnectNamedPipe(pipe.0);
            }
            if should_break {
                break;
            }
        }
    });
    Some(rx)
}

#[cfg(not(any(unix, windows)))]
pub fn claim(_dev: bool) -> Option<Receiver<()>> {
    let (_tx, rx) = channel();
    Some(rx)
}

#[cfg(test)]
mod tests {
    use super::windows_pipe_name;

    #[test]
    fn windows_pipe_name_sanitizes_user_and_profile() {
        assert_eq!(
            windows_pipe_name(false, Some("alice")),
            r"\\.\pipe\aiyu-relay-alice"
        );
        assert_eq!(
            windows_pipe_name(true, Some("alice-1_2")),
            r"\\.\pipe\aiyu-relay-dev-alice-1_2"
        );
        assert_eq!(
            windows_pipe_name(false, Some(r"CORP\jane.doe (work)")),
            r"\\.\pipe\aiyu-relay-CORP_jane_doe__work_"
        );
        assert_eq!(windows_pipe_name(false, None), r"\\.\pipe\aiyu-relay-user");
        assert_eq!(
            windows_pipe_name(true, Some("")),
            r"\\.\pipe\aiyu-relay-dev-user"
        );
    }
}
