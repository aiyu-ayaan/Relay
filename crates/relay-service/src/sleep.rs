//! Sleep/wake watcher (doc 09 §2): listens for logind `PrepareForSleep(false)`
//! on Linux over the system D-Bus, and `WM_POWERBROADCAST` resume broadcasts on
//! Windows via a hidden message-only window (`HWND_MESSAGE`), with zero polling.

#[cfg(any(windows, test))]
use std::time::{Duration, Instant};

use tokio::sync::mpsc::UnboundedSender;

use crate::UiCommand;

#[cfg(any(windows, test))]
const RESUME_DEDUP_WINDOW: Duration = Duration::from_secs(2);

/// Tracks the last emitted wake timestamp so back-to-back Windows resume
/// notifications (`PBT_APMRESUMEAUTOMATIC` + `PBT_APMRESUMESUSPEND`) within
/// 2 seconds collapse into a single `UiCommand::Wake`.
#[cfg(any(windows, test))]
#[derive(Debug, Default)]
struct ResumeDeduper {
    last_wake: Option<Instant>,
}

#[cfg(any(windows, test))]
impl ResumeDeduper {
    fn should_emit(&mut self, now: Instant) -> bool {
        if let Some(prev) = self.last_wake
            && now.saturating_duration_since(prev) < RESUME_DEDUP_WINDOW
        {
            return false;
        }
        self.last_wake = Some(now);
        true
    }
}

#[cfg(target_os = "linux")]
pub fn spawn(tx: UnboundedSender<UiCommand>) {
    tokio::spawn(async move {
        if let Err(e) = watch(tx).await {
            tracing::debug!("sleep/wake watcher unavailable: {e:#}");
        }
    });
}

#[cfg(target_os = "linux")]
async fn watch(tx: UnboundedSender<UiCommand>) -> anyhow::Result<()> {
    use futures_util::StreamExt;

    let conn = zbus::Connection::system().await?;
    let proxy = zbus::Proxy::new(
        &conn,
        "org.freedesktop.login1",
        "/org/freedesktop/login1",
        "org.freedesktop.login1.Manager",
    )
    .await?;
    let mut stream = proxy.receive_signal("PrepareForSleep").await?;
    tracing::debug!("watching logind PrepareForSleep");
    while let Some(msg) = stream.next().await {
        if let Ok(false) = msg.body().deserialize::<bool>() {
            tracing::info!("system woke from sleep; re-announcing Relay");
            if tx.send(UiCommand::Wake).is_err() {
                break;
            }
        }
    }
    Ok(())
}

#[cfg(windows)]
pub fn spawn(tx: UnboundedSender<UiCommand>) {
    let rt = tokio::runtime::Handle::try_current().ok();
    if let Err(e) = std::thread::Builder::new()
        .name("relay-sleep-watcher".into())
        .spawn(move || win::watch(tx, rt))
    {
        tracing::debug!("sleep/wake watcher thread failed to start: {e}");
    }
}

#[cfg(windows)]
mod win {
    use std::sync::Arc;
    use std::sync::atomic::{AtomicBool, Ordering};
    use std::time::Instant;

    use tokio::sync::mpsc::UnboundedSender;
    use windows_sys::Win32::Foundation::{
        ERROR_CLASS_ALREADY_EXISTS, GetLastError, HWND, LPARAM, LRESULT, WPARAM,
    };
    use windows_sys::Win32::System::LibraryLoader::GetModuleHandleW;
    use windows_sys::Win32::UI::WindowsAndMessaging::{
        CREATESTRUCTW, CreateWindowExW, DefWindowProcW, DestroyWindow, DispatchMessageW,
        GWLP_USERDATA, GetMessageW, GetWindowLongPtrW, HWND_MESSAGE, IsWindow, MSG,
        PBT_APMRESUMEAUTOMATIC, PBT_APMRESUMESUSPEND, PostMessageW, PostQuitMessage,
        RegisterClassExW, SetWindowLongPtrW, TranslateMessage, UnregisterClassW, WM_CLOSE,
        WM_DESTROY, WM_NCCREATE, WM_NCDESTROY, WM_POWERBROADCAST, WNDCLASSEXW,
    };

    use super::ResumeDeduper;
    use crate::UiCommand;

    struct WatcherState {
        tx: UnboundedSender<UiCommand>,
        deduper: ResumeDeduper,
    }

    fn to_wide_null(s: &str) -> Vec<u16> {
        s.encode_utf16().chain(std::iter::once(0)).collect()
    }

    pub fn watch(tx: UnboundedSender<UiCommand>, rt: Option<tokio::runtime::Handle>) {
        if tx.is_closed() {
            return;
        }

        let class_name = to_wide_null("RelaySleepWatcher");
        let window_name = to_wide_null("RelaySleepWatcherWindow");
        // SAFETY: NULL requests the current executable's module handle.
        let hinstance = unsafe { GetModuleHandleW(std::ptr::null()) };

        let wc = WNDCLASSEXW {
            cbSize: std::mem::size_of::<WNDCLASSEXW>() as u32,
            lpfnWndProc: Some(wnd_proc),
            hInstance: hinstance,
            lpszClassName: class_name.as_ptr(),
            ..Default::default()
        };

        // SAFETY: `wc` has valid `cbSize` and null-terminated `lpszClassName`.
        let atom = unsafe { RegisterClassExW(&wc) };
        if atom == 0 && unsafe { GetLastError() } != ERROR_CLASS_ALREADY_EXISTS {
            tracing::debug!("RegisterClassExW failed for sleep watcher");
            return;
        }

        let mut state = WatcherState {
            tx: tx.clone(),
            deduper: ResumeDeduper::default(),
        };

        // SAFETY: `class_name` and `window_name` are null-terminated UTF-16 strings; `state` outlives the message loop.
        let hwnd = unsafe {
            CreateWindowExW(
                0,
                class_name.as_ptr(),
                window_name.as_ptr(),
                0,
                0,
                0,
                0,
                0,
                HWND_MESSAGE,
                std::ptr::null_mut(),
                hinstance,
                (&raw mut state).cast(),
            )
        };

        if hwnd.is_null() {
            tracing::debug!("CreateWindowExW failed for sleep watcher");
            // SAFETY: `class_name` was registered with `hinstance`.
            unsafe {
                UnregisterClassW(class_name.as_ptr(), hinstance);
            }
            return;
        }

        let alive = Arc::new(AtomicBool::new(true));
        let close_task = rt.map(|handle| {
            let hwnd_addr = hwnd as usize;
            let alive_task = Arc::clone(&alive);
            handle.spawn(async move {
                tx.closed().await;
                if alive_task.load(Ordering::Acquire) {
                    // SAFETY: `hwnd_addr` remains valid until `alive` is cleared; `PostMessageW` is thread-safe.
                    unsafe {
                        PostMessageW(hwnd_addr as HWND, WM_CLOSE, 0, 0);
                    }
                }
            })
        });

        let mut msg = MSG::default();
        loop {
            // SAFETY: `msg` is valid writable memory; null HWND receives thread messages including `WM_QUIT`.
            let ret = unsafe { GetMessageW(&mut msg, std::ptr::null_mut(), 0, 0) };
            if ret <= 0 {
                break;
            }
            // SAFETY: `msg` was initialized by `GetMessageW`.
            unsafe {
                TranslateMessage(&msg);
                DispatchMessageW(&msg);
            }
        }

        alive.store(false, Ordering::Release);
        if let Some(task) = close_task {
            task.abort();
        }
        // SAFETY: Ensure the window is destroyed before `state` drops if `GetMessageW` exited on error.
        unsafe {
            if IsWindow(hwnd) != 0 {
                DestroyWindow(hwnd);
            }
            UnregisterClassW(class_name.as_ptr(), hinstance);
        }
    }

    unsafe extern "system" fn wnd_proc(
        hwnd: HWND,
        msg: u32,
        wparam: WPARAM,
        lparam: LPARAM,
    ) -> LRESULT {
        match msg {
            WM_NCCREATE => {
                let cs = lparam as *const CREATESTRUCTW;
                if !cs.is_null() {
                    // SAFETY: `lparam` points to `CREATESTRUCTW` during `WM_NCCREATE`.
                    let ptr = unsafe { (*cs).lpCreateParams as isize };
                    // SAFETY: `hwnd` is a valid window handle.
                    unsafe {
                        SetWindowLongPtrW(hwnd, GWLP_USERDATA, ptr);
                    }
                }
                // SAFETY: Returning `DefWindowProcW` for `WM_NCCREATE` is required for window creation to succeed.
                unsafe { DefWindowProcW(hwnd, msg, wparam, lparam) }
            }
            WM_POWERBROADCAST => {
                if wparam == PBT_APMRESUMEAUTOMATIC as usize
                    || wparam == PBT_APMRESUMESUSPEND as usize
                {
                    // SAFETY: `GWLP_USERDATA` stores the `WatcherState` pointer until `WM_NCDESTROY`.
                    let ptr =
                        unsafe { GetWindowLongPtrW(hwnd, GWLP_USERDATA) as *mut WatcherState };
                    if !ptr.is_null() {
                        // SAFETY: Single-threaded window procedure; `state` lives on `watch()`'s stack.
                        let state = unsafe { &mut *ptr };
                        if state.tx.is_closed() {
                            // SAFETY: `hwnd` is a valid window handle.
                            unsafe {
                                DestroyWindow(hwnd);
                            }
                        } else if state.deduper.should_emit(Instant::now()) {
                            tracing::info!("system woke from sleep; re-announcing Relay");
                            if state.tx.send(UiCommand::Wake).is_err() {
                                // SAFETY: `hwnd` is a valid window handle.
                                unsafe {
                                    DestroyWindow(hwnd);
                                }
                            }
                        }
                    }
                    return 1;
                }
                // SAFETY: Forward unhandled `WM_POWERBROADCAST` events.
                unsafe { DefWindowProcW(hwnd, msg, wparam, lparam) }
            }
            WM_CLOSE => {
                // SAFETY: `hwnd` is a valid window handle.
                unsafe {
                    DestroyWindow(hwnd);
                }
                0
            }
            WM_DESTROY => {
                // SAFETY: Posts `WM_QUIT` to terminate the message loop cleanly.
                unsafe {
                    PostQuitMessage(0);
                }
                0
            }
            WM_NCDESTROY => {
                // SAFETY: Clear user data pointer before destruction finishes.
                unsafe {
                    SetWindowLongPtrW(hwnd, GWLP_USERDATA, 0);
                    DefWindowProcW(hwnd, msg, wparam, lparam)
                }
            }
            _ => unsafe { DefWindowProcW(hwnd, msg, wparam, lparam) },
        }
    }
}

#[cfg(not(any(target_os = "linux", windows)))]
pub fn spawn(_tx: UnboundedSender<UiCommand>) {}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn resume_deduper_suppresses_events_within_two_seconds() {
        let mut deduper = ResumeDeduper::default();
        let t0 = Instant::now();

        assert!(deduper.should_emit(t0));
        assert!(!deduper.should_emit(t0 + Duration::from_millis(50)));
        assert!(!deduper.should_emit(t0 + Duration::from_millis(1999)));
        assert!(deduper.should_emit(t0 + Duration::from_secs(2)));
        assert!(!deduper.should_emit(t0 + Duration::from_millis(3500)));
        assert!(deduper.should_emit(t0 + Duration::from_secs(4)));
    }
}
