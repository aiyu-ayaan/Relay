//! The phone's screen in its own window (D12), with optional mouse/touch and
//! keyboard control when Android's `RelayControlService` is enabled. Access
//! units from `relay-feature-screen` go to one decoder thread, started on the
//! first unit and idle (blocked on its channel) otherwise. Only the newest
//! decoded picture reaches the UI thread; older ones are dropped, never queued.

use std::cell::{OnceCell, RefCell};
use std::rc::Rc;
use std::sync::mpsc::{SyncSender, TrySendError, sync_channel};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::Instant;

use relay_core::protocol::Frame;
use slint::{ComponentHandle, Rgba8Pixel, SharedPixelBuffer};

use crate::MirrorWindow;

/// Units waiting for the decoder; past this the stream is behind and units are dropped.
const QUEUE: usize = 120;
/// Largest picture shown, per side (the phone is asked for 1280; peer data, so capped).
const MAX_SIDE: usize = relay_feature_screen::MAX_SIDE as usize;
/// Normalized pointer travel below which down→up is sent as a tap instead of a drag.
const TAP_SLOP: f32 = 0.015;
/// Extra window height for the bottom navigation/hint bar.
const BAR_HEIGHT: f32 = 48.0;

type Unit = (String, Vec<u8>);
type Picture = (String, SharedPixelBuffer<Rgba8Pixel>);

static TX: OnceLock<SyncSender<Unit>> = OnceLock::new();
/// The newest decoded picture, and whether the UI thread already has a wake-up queued for it.
static LATEST: Mutex<(Option<Picture>, bool)> = Mutex::new((None, false));

/// The service's sink for `screen` video: hands units to the decoder thread without blocking.
pub fn sink() -> relay_feature_screen::Sink {
    Arc::new(|device: &str, _pts: u64, unit: &[u8]| {
        let tx = TX.get_or_init(|| {
            let (tx, rx) = sync_channel::<Unit>(QUEUE);
            std::thread::Builder::new()
                .name("relay-mirror".into())
                .spawn(move || decode_loop(rx))
                .expect("spawn decoder");
            tx
        });
        if let Err(TrySendError::Full(_)) = tx.try_send((device.to_string(), unit.to_vec())) {
            tracing::debug!("mirror: decoder behind, unit dropped");
        }
    })
}

fn decode_loop(rx: std::sync::mpsc::Receiver<Unit>) {
    use openh264::decoder::Decoder;
    use openh264::formats::YUVSource;
    let mut dec: Option<(String, Decoder)> = None;
    for (device, unit) in rx {
        // An empty unit: that phone's stream ended (disconnect or a new session).
        if unit.is_empty() {
            if dec.as_ref().is_some_and(|(d, _)| *d == device) {
                dec = None;
            }
            continue;
        }
        if dec.as_ref().is_none_or(|(d, _)| *d != device) {
            match Decoder::new() {
                Ok(d) => dec = Some((device.clone(), d)),
                Err(e) => {
                    tracing::warn!("mirror: decoder: {e}");
                    continue;
                }
            }
        }
        let Some((_, d)) = dec.as_mut() else { continue };
        let yuv = match d.decode(&unit) {
            Ok(Some(yuv)) => yuv,
            Ok(None) => continue,
            Err(e) => {
                tracing::debug!("mirror: bad unit: {e}");
                continue;
            }
        };
        let (w, h) = yuv.dimensions();
        if w == 0 || h == 0 || w > MAX_SIDE || h > MAX_SIDE {
            continue;
        }
        let mut buf = SharedPixelBuffer::<Rgba8Pixel>::new(w as u32, h as u32);
        yuv.write_rgba8(buf.make_mut_bytes());
        let wake = {
            let mut l = LATEST.lock().unwrap_or_else(|e| e.into_inner());
            l.0 = Some((device, buf));
            !std::mem::replace(&mut l.1, true)
        };
        if wake {
            let _ = slint::invoke_from_event_loop(show_latest);
        }
    }
}

thread_local! {
    static WIN: OnceCell<MirrorWindow> = const { OnceCell::new() };
    /// The phone being mirrored, as `(id, name)`.
    static PHONE: RefCell<Option<(String, String)>> = const { RefCell::new(None) };
    /// Pointer press start `(x, y, instant)` for classifying tap vs drag.
    static PRESS: RefCell<Option<(f32, f32, Instant)>> = const { RefCell::new(None) };
}

fn show_latest() {
    let picture = {
        let mut l = LATEST.lock().unwrap_or_else(|e| e.into_inner());
        l.1 = false;
        l.0.take()
    };
    let Some((device, buf)) = picture else { return };
    if !active(&device) {
        return;
    }
    let (bw, bh) = (buf.width() as i32, buf.height() as i32);
    with_win(|w| {
        if w.get_video_w() != bw || w.get_video_h() != bh {
            w.set_video_w(bw);
            w.set_video_h(bh);
        }
        w.set_frame(slint::Image::from_rgba8(buf));
        w.set_has_frame(true);
        // Video means sharing started.
        if w.get_status() == "waiting" {
            w.set_status("".into());
        }
    });
}

fn with_win(f: impl FnOnce(&MirrorWindow)) {
    WIN.with(|c| {
        if let Some(w) = c.get() {
            f(w);
        }
    });
}

type InputSender = Rc<dyn Fn(&str, Frame)>;

fn send_to_active(send: &InputSender, frame: Option<Frame>) {
    let Some(frame) = frame else { return };
    if let Some((id, _)) = PHONE.with(|p| p.borrow().clone()) {
        send(&id, frame);
    }
}

/// Creates the window once. `start` asks the phone again; `stop` ends the phone's sharing;
/// `send_input` forwards `screen.input` frames while control is enabled.
pub fn init(
    start: impl Fn(&str) + 'static,
    stop: impl Fn(&str) + 'static,
    send_input: impl Fn(&str, Frame) + 'static,
) {
    let send: InputSender = Rc::new(send_input);
    WIN.with(|c| {
        if c.get().is_some() {
            return;
        }
        let Ok(w) = MirrorWindow::new() else {
            tracing::warn!("mirror: window");
            return;
        };
        w.on_retry(move || {
            if let Some((id, _)) = PHONE.with(|p| p.borrow().clone()) {
                with_win(|w| w.set_status("waiting".into()));
                start(&id);
            }
        });
        w.on_pointer_down(move |x, y| {
            PRESS.with(|p| *p.borrow_mut() = Some((x, y, Instant::now())));
        });
        let s = send.clone();
        w.on_pointer_up(move |x2, y2| {
            let Some((x1, y1, started)) = PRESS.with(|p| p.borrow_mut().take()) else {
                return;
            };
            let ms = started.elapsed().as_millis().min(2000) as u32;
            let dist = (x2 - x1).hypot(y2 - y1);
            let frame = if dist < TAP_SLOP {
                relay_feature_screen::tap_frame(x2, y2, ms.max(40))
            } else {
                relay_feature_screen::drag_frame(x1, y1, x2, y2, ms.max(60))
            };
            send_to_active(&s, frame);
        });
        let s = send.clone();
        w.on_scroll_input(move |x, y, dx, dy| {
            send_to_active(&s, relay_feature_screen::scroll_frame(x, y, dx, dy));
        });
        let s = send.clone();
        w.on_nav_action(move |action| {
            send_to_active(&s, relay_feature_screen::nav_frame(&action));
        });
        let s = send.clone();
        w.on_key_input(move |key| {
            send_to_active(&s, relay_feature_screen::key_frame(&key));
        });
        let s = send.clone();
        w.on_text_input(move |text| {
            // Slint encodes non-character keys (arrows, F-keys) in Unicode Private Use Area.
            let filtered: String = text
                .chars()
                .filter(|c| !('\u{E000}'..='\u{F8FF}').contains(c))
                .collect();
            send_to_active(&s, relay_feature_screen::text_frame(&filtered));
        });
        w.window().on_close_requested(move || {
            PRESS.with(|p| *p.borrow_mut() = None);
            if let Some((id, _)) = PHONE.with(|p| p.borrow_mut().take()) {
                stop(&id);
            }
            slint::CloseRequestResponse::HideWindow
        });
        let _ = c.set(w);
    });
}

/// Whether the window is showing `device`'s screen (or waiting for it).
pub fn active(device: &str) -> bool {
    PHONE.with(|p| p.borrow().as_ref().is_some_and(|(id, _)| id == device))
}

/// Whether `device`'s screen is live in the window: video playing, not waiting, turned down or stopped.
pub fn streaming(device: &str) -> bool {
    let mut live = false;
    if active(device) {
        with_win(|w| live = w.get_has_frame() && w.get_status().is_empty());
    }
    live
}

/// Opens the window for `device` while the phone asks the person to share.
pub fn open(device: &str, name: &str, dark: bool) {
    PHONE.with(|p| *p.borrow_mut() = Some((device.to_string(), name.to_string())));
    PRESS.with(|p| *p.borrow_mut() = None);
    with_win(|w| {
        w.set_phone_name(name.into());
        w.set_dark(dark);
        w.set_has_frame(false);
        w.set_control_enabled(false);
        w.set_status("waiting".into());
        let _ = w.show();
    });
}

/// `screen.started` / `screen.stopped` / `screen.control` from `device`.
pub fn event(device: &str, op: &str, w_px: u32, h_px: u32, reason: &str, control: bool) {
    if !active(device) {
        return;
    }
    with_win(|w| match op {
        "started" if w_px > 0 && h_px > 0 => {
            w.set_video_w(w_px as i32);
            w.set_video_h(h_px as i32);
            w.set_control_enabled(control);
            // Fit the phone's aspect at a comfortable height plus the bottom bar.
            let h = 760.0_f32;
            let width = h * w_px as f32 / h_px as f32;
            w.window()
                .set_size(slint::LogicalSize::new(width, h + BAR_HEIGHT));
        }
        "control" => {
            w.set_control_enabled(control);
        }
        "stopped" => {
            PRESS.with(|p| *p.borrow_mut() = None);
            w.set_has_frame(false);
            w.set_status(reason.into());
        }
        _ => {}
    });
}

/// Called on every link snapshot: the mirrored phone went offline.
pub fn offline(online: &[(String, String)]) {
    let gone = PHONE.with(|p| {
        p.borrow()
            .as_ref()
            .is_some_and(|(id, _)| !online.iter().any(|(o, _)| o == id))
    });
    if gone {
        with_win(|w| {
            w.set_has_frame(false);
            w.set_status("offline".into());
        });
    }
}
