//! Single instance (doc 09 §2): the first `relay` acquires an atomic OS lock
//! (flock + Unix socket on Unix; named mutex + named pipe on Windows); a second
//! launch connects, asks it to show, and exits (never failing open).

#[cfg(unix)]
use std::path::{Path, PathBuf};
use std::sync::mpsc::{Receiver, channel};

#[cfg_attr(not(windows), allow(dead_code))]
fn sanitize_user(user: Option<&str>) -> String {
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
    if sanitized.is_empty() {
        "user".to_string()
    } else {
        sanitized
    }
}

#[cfg_attr(not(windows), allow(dead_code))]
fn windows_pipe_name(dev: bool, user: Option<&str>) -> String {
    let prefix = if dev {
        r"\\.\pipe\aiyu-relay-dev-"
    } else {
        r"\\.\pipe\aiyu-relay-"
    };
    format!("{prefix}{}", sanitize_user(user))
}

#[cfg_attr(not(windows), allow(dead_code))]
fn windows_mutex_name(dev: bool, user: Option<&str>) -> String {
    let prefix = if dev {
        r"Local\aiyu-relay-dev-"
    } else {
        r"Local\aiyu-relay-"
    };
    format!("{prefix}{}", sanitize_user(user))
}

/// Held for the lifetime of the primary instance; `Drop` cleans up the lock
/// and focus IPC endpoint after the service shuts down.
#[cfg(unix)]
pub struct InstanceGuard {
    sock_path: PathBuf,
    _lock_file: std::fs::File,
    focus_rx: Option<Receiver<()>>,
}

#[cfg(unix)]
impl InstanceGuard {
    pub fn take_focus_rx(&mut self) -> Option<Receiver<()>> {
        self.focus_rx.take()
    }
}

#[cfg(unix)]
impl Drop for InstanceGuard {
    fn drop(&mut self) {
        // Remove socket while still holding the lock so a replacement instance
        // cannot bind it first and have us unlink its socket.
        let _ = std::fs::remove_file(&self.sock_path);
    }
}

#[cfg(unix)]
pub(crate) fn claim_in(dir: &Path, name: &str) -> Option<InstanceGuard> {
    use std::fs::{OpenOptions, TryLockError};
    use std::io::{Read, Seek, SeekFrom, Write};
    use std::os::unix::net::{UnixListener, UnixStream};
    use std::time::Duration;

    if let Err(e) = std::fs::create_dir_all(dir) {
        tracing::warn!("single-instance runtime dir unavailable: {e}");
        return None;
    }
    let lock_path = dir.join(format!("{name}.lock"));
    let sock_path = dir.join(format!("{name}.sock"));

    let mut lock_file = match OpenOptions::new()
        .create(true)
        .read(true)
        .write(true)
        .truncate(false)
        .open(&lock_path)
    {
        Ok(f) => f,
        Err(e) => {
            tracing::warn!("single-instance lock open failed: {e}");
            return None;
        }
    };

    match lock_file.try_lock() {
        Ok(()) => {
            if lock_file.set_len(0).is_ok() && lock_file.seek(SeekFrom::Start(0)).is_ok() {
                let _ = writeln!(lock_file, "{}", std::process::id());
                let _ = lock_file.flush();
            }
            if let Err(e) = std::fs::remove_file(&sock_path)
                && e.kind() != std::io::ErrorKind::NotFound
            {
                tracing::warn!("failed to remove stale single-instance socket: {e}");
            }
            let listener = match UnixListener::bind(&sock_path) {
                Ok(l) => l,
                Err(e) => {
                    tracing::warn!("single-instance socket bind failed: {e}");
                    return None;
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
            Some(InstanceGuard {
                sock_path,
                _lock_file: lock_file,
                focus_rx: Some(rx),
            })
        }
        Err(TryLockError::WouldBlock) => {
            for _ in 0..20 {
                match UnixStream::connect(&sock_path) {
                    Ok(mut s) => {
                        let _ = s.write_all(b"show");
                        break;
                    }
                    Err(_) => std::thread::sleep(Duration::from_millis(50)),
                }
            }
            None
        }
        Err(TryLockError::Error(e)) => {
            tracing::warn!("single-instance lock failed: {e}");
            None
        }
    }
}

/// `Some(guard)` for the first instance, `None` when one already runs (or locking fails).
#[cfg(unix)]
pub fn claim(dev: bool) -> Option<InstanceGuard> {
    let dir = dirs::runtime_dir().unwrap_or_else(std::env::temp_dir);
    let name = if dev { "relay-dev" } else { "relay" };
    claim_in(&dir, name)
}

#[cfg(windows)]
pub struct InstanceGuard {
    mutex: windows_sys::Win32::Foundation::HANDLE,
    wide_pipe: Vec<u16>,
    closing: std::sync::Arc<std::sync::atomic::AtomicBool>,
    finished: std::sync::Arc<std::sync::atomic::AtomicBool>,
    thread: Option<std::thread::JoinHandle<()>>,
    focus_rx: Option<Receiver<()>>,
}

#[cfg(windows)]
impl InstanceGuard {
    pub fn take_focus_rx(&mut self) -> Option<Receiver<()>> {
        self.focus_rx.take()
    }
}

#[cfg(windows)]
impl Drop for InstanceGuard {
    fn drop(&mut self) {
        use std::sync::atomic::Ordering;
        use windows_sys::Win32::Foundation::{CloseHandle, GENERIC_WRITE, INVALID_HANDLE_VALUE};
        use windows_sys::Win32::Storage::FileSystem::{CreateFileW, OPEN_EXISTING};
        use windows_sys::Win32::System::Threading::ReleaseMutex;

        self.closing.store(true, Ordering::Release);
        for _ in 0..20 {
            if self.finished.load(Ordering::Acquire) {
                break;
            }
            let client = unsafe {
                CreateFileW(
                    self.wide_pipe.as_ptr(),
                    GENERIC_WRITE,
                    0,
                    std::ptr::null(),
                    OPEN_EXISTING,
                    0,
                    std::ptr::null_mut(),
                )
            };
            if client != INVALID_HANDLE_VALUE {
                unsafe {
                    CloseHandle(client);
                }
                break;
            }
            std::thread::sleep(std::time::Duration::from_millis(10));
        }
        if let Some(thread) = self.thread.take() {
            let _ = thread.join();
        }
        unsafe {
            ReleaseMutex(self.mutex);
            CloseHandle(self.mutex);
        }
    }
}

/// `Some(guard)` for the first instance, `None` when one already runs (or locking fails).
#[cfg(windows)]
pub fn claim(dev: bool) -> Option<InstanceGuard> {
    use std::sync::Arc;
    use std::sync::atomic::{AtomicBool, Ordering};
    use windows_sys::Win32::Foundation::{
        CloseHandle, ERROR_ALREADY_EXISTS, ERROR_FILE_NOT_FOUND, ERROR_PIPE_BUSY,
        ERROR_PIPE_CONNECTED, GENERIC_WRITE, GetLastError, HANDLE, INVALID_HANDLE_VALUE,
    };
    use windows_sys::Win32::Storage::FileSystem::{
        CreateFileW, FILE_FLAG_FIRST_PIPE_INSTANCE, OPEN_EXISTING, PIPE_ACCESS_INBOUND, ReadFile,
        WriteFile,
    };
    use windows_sys::Win32::System::Pipes::{
        ConnectNamedPipe, CreateNamedPipeW, DisconnectNamedPipe, PIPE_READMODE_BYTE,
        PIPE_REJECT_REMOTE_CLIENTS, PIPE_TYPE_BYTE, PIPE_WAIT, WaitNamedPipeW,
    };
    use windows_sys::Win32::System::Threading::{CreateMutexW, ReleaseMutex};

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
    let mutex_name = windows_mutex_name(dev, user.as_deref());
    let wide_mutex: Vec<u16> = mutex_name
        .encode_utf16()
        .chain(std::iter::once(0))
        .collect();
    let pipe_name = windows_pipe_name(dev, user.as_deref());
    let wide_pipe: Vec<u16> = pipe_name.encode_utf16().chain(std::iter::once(0)).collect();

    let mutex = unsafe { CreateMutexW(std::ptr::null(), 1, wide_mutex.as_ptr()) };
    if mutex.is_null() {
        let err = unsafe { GetLastError() };
        tracing::warn!("single-instance CreateMutexW failed: error {err}");
        return None;
    }
    if unsafe { GetLastError() } == ERROR_ALREADY_EXISTS {
        unsafe {
            CloseHandle(mutex);
        }
        let deadline = std::time::Instant::now() + std::time::Duration::from_secs(1);
        loop {
            let client = unsafe {
                CreateFileW(
                    wide_pipe.as_ptr(),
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
                break;
            }
            let err = unsafe { GetLastError() };
            if std::time::Instant::now() >= deadline {
                tracing::warn!("single-instance pipe connect timed out: error {err}");
                break;
            }
            if err == ERROR_PIPE_BUSY {
                unsafe {
                    WaitNamedPipeW(wide_pipe.as_ptr(), 100);
                }
            } else if err == ERROR_FILE_NOT_FOUND {
                std::thread::sleep(std::time::Duration::from_millis(50));
            } else {
                tracing::warn!("single-instance pipe connect failed: error {err}");
                break;
            }
        }
        return None;
    }

    let pipe = unsafe {
        CreateNamedPipeW(
            wide_pipe.as_ptr(),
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
        unsafe {
            ReleaseMutex(mutex);
            CloseHandle(mutex);
        }
        return None;
    }

    let pipe = PipeHandle(pipe);
    let closing = Arc::new(AtomicBool::new(false));
    let finished = Arc::new(AtomicBool::new(false));
    let closing_thread = Arc::clone(&closing);
    let finished_thread = Arc::clone(&finished);
    let (tx, rx) = channel();
    let thread = std::thread::spawn(move || {
        let pipe = pipe;
        loop {
            if closing_thread.load(Ordering::Acquire) {
                break;
            }
            let ok = unsafe { ConnectNamedPipe(pipe.0, std::ptr::null_mut()) };
            if ok == 0 {
                let err = unsafe { GetLastError() };
                if err != ERROR_PIPE_CONNECTED {
                    tracing::warn!("single-instance ConnectNamedPipe failed: error {err}");
                    break;
                }
            }
            if closing_thread.load(Ordering::Acquire) {
                unsafe {
                    DisconnectNamedPipe(pipe.0);
                }
                break;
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
            let should_break = closing_thread.load(Ordering::Acquire)
                || (total == buf.len() && &buf == b"show" && tx.send(()).is_err());
            unsafe {
                DisconnectNamedPipe(pipe.0);
            }
            if should_break {
                break;
            }
        }
        finished_thread.store(true, Ordering::Release);
    });
    Some(InstanceGuard {
        mutex,
        wide_pipe,
        closing,
        finished,
        thread: Some(thread),
        focus_rx: Some(rx),
    })
}

#[cfg(not(any(unix, windows)))]
pub struct InstanceGuard {
    focus_rx: Option<Receiver<()>>,
}

#[cfg(not(any(unix, windows)))]
impl InstanceGuard {
    pub fn take_focus_rx(&mut self) -> Option<Receiver<()>> {
        self.focus_rx.take()
    }
}

#[cfg(not(any(unix, windows)))]
pub fn claim(_dev: bool) -> Option<InstanceGuard> {
    let (_tx, rx) = channel();
    Some(InstanceGuard { focus_rx: Some(rx) })
}

#[cfg(test)]
mod tests {
    use super::{windows_mutex_name, windows_pipe_name};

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

    #[test]
    fn windows_mutex_name_sanitizes_user_and_profile() {
        assert_eq!(
            windows_mutex_name(false, Some("alice")),
            r"Local\aiyu-relay-alice"
        );
        assert_eq!(
            windows_mutex_name(true, Some("alice-1_2")),
            r"Local\aiyu-relay-dev-alice-1_2"
        );
        assert_eq!(
            windows_mutex_name(false, Some(r"CORP\jane.doe (work)")),
            r"Local\aiyu-relay-CORP_jane_doe__work_"
        );
        assert_eq!(windows_mutex_name(false, None), r"Local\aiyu-relay-user");
        assert_eq!(
            windows_mutex_name(true, Some("")),
            r"Local\aiyu-relay-dev-user"
        );
    }

    #[cfg(unix)]
    mod unix_tests {
        use std::os::unix::net::UnixListener;
        use std::path::PathBuf;
        use std::sync::atomic::{AtomicU64, Ordering};
        use std::time::Duration;

        use super::super::claim_in;

        struct TempDir(PathBuf);

        impl TempDir {
            fn new() -> Self {
                static COUNTER: AtomicU64 = AtomicU64::new(1);
                let n = COUNTER.fetch_add(1, Ordering::Relaxed);
                let path = std::env::temp_dir()
                    .join(format!("relay-instance-test-{}-{n}", std::process::id()));
                std::fs::create_dir_all(&path).unwrap();
                Self(path)
            }
        }

        impl Drop for TempDir {
            fn drop(&mut self) {
                let _ = std::fs::remove_dir_all(&self.0);
            }
        }

        #[test]
        fn claim_lifecycle_focus_and_drop_cleanup() {
            let dir = TempDir::new();
            let mut guard1 = claim_in(&dir.0, "relay").expect("first claim should succeed");
            let rx1 = guard1.take_focus_rx().expect("focus_rx available once");
            assert!(guard1.take_focus_rx().is_none());
            assert!(dir.0.join("relay.sock").exists());
            assert!(dir.0.join("relay.lock").exists());

            // Second claim fails and notifies the first instance to show.
            assert!(claim_in(&dir.0, "relay").is_none());
            rx1.recv_timeout(Duration::from_secs(2))
                .expect("focus signal should arrive on second claim");

            // Dropping the guard removes the socket and allows a third claim.
            drop(guard1);
            assert!(!dir.0.join("relay.sock").exists());
            let guard3 = claim_in(&dir.0, "relay").expect("third claim after drop should succeed");
            assert!(dir.0.join("relay.sock").exists());
            drop(guard3);
        }

        #[test]
        fn stale_socket_without_lock_is_cleaned_up() {
            let dir = TempDir::new();
            let sock_path = dir.0.join("relay.sock");
            let stale_listener = UnixListener::bind(&sock_path).unwrap();
            drop(stale_listener);
            assert!(sock_path.exists());

            let guard =
                claim_in(&dir.0, "relay").expect("claim should remove stale socket and succeed");
            assert!(sock_path.exists());
            drop(guard);
            assert!(!sock_path.exists());
        }
    }
}
