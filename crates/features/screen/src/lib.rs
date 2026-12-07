//! `screen.*` (doc 05 §5, D12): the phone's screen, with optional remote
//! control via Android's `AccessibilityService` (off by default, hard rule 4).
//! The phone encodes H.264 with `MediaCodec` and sends one Annex-B access unit
//! per binary chunk of kind [`KIND`]; this crate hands them to the desktop's
//! decoder sink untouched. The decoder treats them as untrusted (size limits,
//! hard rule 3).

use std::sync::Arc;

use relay_core::protocol::{BinHeader, Frame};
use relay_feature::{Ctx, Feature};
use serde::Deserialize;
use serde_json::json;

pub const START: &str = "screen.start";
pub const STOP: &str = "screen.stop";
pub const STARTED: &str = "screen.started";
pub const STOPPED: &str = "screen.stopped";
pub const CONTROL: &str = "screen.control";
pub const INPUT: &str = "screen.input";
/// Binary chunk kind of a video access unit (doc 05 §3).
pub const KIND: u8 = 2;
/// Largest frame size accepted from the phone, per side.
pub const MAX_SIDE: u32 = 4096;
/// Longest side the desktop asks for: enough for a window, cheap to encode.
pub const DEFAULT_MAX: u32 = 1280;
/// Maximum characters in one `screen.input` text payload.
pub const MAX_TEXT: usize = 1024;

/// Receives `(device_id, presentation time in µs, access unit)`; must not block.
pub type Sink = Arc<dyn Fn(&str, u64, &[u8]) + Send + Sync>;

#[derive(Deserialize)]
struct Started {
    w: u32,
    h: u32,
    #[serde(default)]
    control: bool,
}

#[derive(Deserialize)]
struct Stopped {
    #[serde(default)]
    reason: String,
}

#[derive(Deserialize)]
struct Control {
    #[serde(default)]
    enabled: bool,
}

pub struct Screen {
    sink: Sink,
}

impl Screen {
    pub fn new(sink: Sink) -> Self {
        Self { sink }
    }
}

impl Feature for Screen {
    fn cap(&self) -> &'static str {
        "screen"
    }

    fn handle(&self, ctx: &Ctx, frame: &Frame) {
        let data = match frame.t.as_str() {
            STARTED => frame.body::<Started>().and_then(|s| {
                let ok = (1..=MAX_SIDE).contains(&s.w) && (1..=MAX_SIDE).contains(&s.h);
                ok.then(|| json!({ "op": "started", "w": s.w, "h": s.h, "control": s.control }))
            }),
            STOPPED => frame.body::<Stopped>().map(|s| {
                let reason = match s.reason.as_str() {
                    r @ ("denied" | "ended" | "busy") => r,
                    _ => "error",
                };
                json!({ "op": "stopped", "reason": reason })
            }),
            CONTROL => frame
                .body::<Control>()
                .map(|c| json!({ "op": "control", "control": c.enabled })),
            _ => None,
        };
        if let Some(d) = data {
            ctx.emit(self.cap(), d);
        }
    }

    fn binary_kind(&self) -> Option<u8> {
        Some(KIND)
    }

    fn handle_binary(&self, ctx: &Ctx, header: BinHeader, payload: &[u8]) {
        (self.sink)(&ctx.device_id, header.offset, payload);
    }

    fn disconnected(&self, device_id: &str) {
        // An empty unit tells the decoder the stream is gone.
        (self.sink)(device_id, 0, &[]);
    }
}

/// Ask the phone to share its screen, at most `max` pixels on the long side, then open `pkg` if given.
pub fn start_frame(max: u32, pkg: Option<&str>) -> Frame {
    let mut b = json!({ "max": max.clamp(320, MAX_SIDE) });
    if let Some(p) = pkg {
        b["pkg"] = p.into();
    }
    Frame::new(START, b)
}

pub fn stop_frame() -> Frame {
    Frame::new(STOP, json!({}))
}

fn norm(v: f32) -> Option<f32> {
    v.is_finite().then(|| v.clamp(0.0, 1.0))
}

fn delta(v: f32) -> Option<f32> {
    v.is_finite().then(|| v.clamp(-0.8, 0.8))
}

/// Tap (or long-press) at normalized `(x, y)` in `0..=1` for `ms` milliseconds.
pub fn tap_frame(x: f32, y: f32, ms: u32) -> Option<Frame> {
    let (x, y) = (norm(x)?, norm(y)?);
    Some(Frame::new(
        INPUT,
        json!({ "kind": "tap", "x": x, "y": y, "ms": ms.clamp(10, 2000) }),
    ))
}

/// Drag/swipe from `(x, y)` to `(x2, y2)` in `0..=1` over `ms` milliseconds.
pub fn drag_frame(x: f32, y: f32, x2: f32, y2: f32, ms: u32) -> Option<Frame> {
    let (x, y, x2, y2) = (norm(x)?, norm(y)?, norm(x2)?, norm(y2)?);
    Some(Frame::new(
        INPUT,
        json!({ "kind": "drag", "x": x, "y": y, "x2": x2, "y2": y2, "ms": ms.clamp(30, 2000) }),
    ))
}

/// Scroll anchored at `(x, y)` with finger-movement delta `(dx, dy)` clamped to `-0.8..=0.8`.
pub fn scroll_frame(x: f32, y: f32, dx: f32, dy: f32) -> Option<Frame> {
    let (x, y, dx, dy) = (norm(x)?, norm(y)?, delta(dx)?, delta(dy)?);
    if dx == 0.0 && dy == 0.0 {
        return None;
    }
    Some(Frame::new(
        INPUT,
        json!({ "kind": "scroll", "x": x, "y": y, "dx": dx, "dy": dy }),
    ))
}

/// Global Android navigation action: `"back"`, `"home"`, or `"recents"`.
pub fn nav_frame(action: &str) -> Option<Frame> {
    match action {
        "back" | "home" | "recents" => Some(Frame::new(
            INPUT,
            json!({ "kind": "nav", "action": action }),
        )),
        _ => None,
    }
}

/// Insert UTF-8 text into the focused editable field (control chars stripped except `\n`).
pub fn text_frame(text: &str) -> Option<Frame> {
    let cleaned: String = text
        .chars()
        .filter(|&c| c == '\n' || !c.is_control())
        .take(MAX_TEXT)
        .collect();
    if cleaned.is_empty() {
        return None;
    }
    Some(Frame::new(
        INPUT,
        json!({ "kind": "text", "text": cleaned }),
    ))
}

/// Editing key: `"backspace"` or `"enter"`.
pub fn key_frame(key: &str) -> Option<Frame> {
    match key {
        "backspace" | "enter" => Some(Frame::new(INPUT, json!({ "kind": "key", "key": key }))),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Mutex;
    use tokio::sync::mpsc::unbounded_channel;

    #[test]
    fn checks_sizes_and_forwards_units() {
        let got = Arc::new(Mutex::new(Vec::new()));
        let g = got.clone();
        let screen = Screen::new(Arc::new(move |d: &str, pts, b: &[u8]| {
            g.lock().unwrap().push((d.to_string(), pts, b.len()));
        }));
        let (events, mut ev) = unbounded_channel();
        let ctx = Ctx {
            device_id: "p".into(),
            out: unbounded_channel().0,
            bin: unbounded_channel().0,
            events,
        };
        screen.handle(&ctx, &Frame::new(STARTED, json!({ "w": 0, "h": 10 })));
        screen.handle(
            &ctx,
            &Frame::new(STARTED, json!({ "w": 720, "h": 1280, "control": true })),
        );
        let started = ev.try_recv().unwrap();
        assert_eq!(started.data["h"], 1280);
        assert_eq!(started.data["control"], true);

        screen.handle(&ctx, &Frame::new(CONTROL, json!({ "enabled": false })));
        let ctrl = ev.try_recv().unwrap();
        assert_eq!(ctrl.data["op"], "control");
        assert_eq!(ctrl.data["control"], false);

        screen.handle(&ctx, &Frame::new(STOPPED, json!({ "reason": "x" })));
        assert_eq!(ev.try_recv().unwrap().data["reason"], "error");

        let h = BinHeader {
            kind: KIND,
            xfer: [0; 16],
            offset: 33,
        };
        screen.handle_binary(&ctx, h, &[0, 0, 0, 1, 0x65]);
        screen.disconnected("p");
        assert_eq!(
            *got.lock().unwrap(),
            vec![("p".into(), 33, 5), ("p".into(), 0, 0)]
        );
        assert_eq!(start_frame(10, Some("com.a")).b["max"], 320);
    }

    #[test]
    fn builds_and_validates_input_frames() {
        let tap = tap_frame(-0.5, 1.5, 5).unwrap();
        assert_eq!(tap.t, INPUT);
        assert_eq!(tap.b["kind"], "tap");
        assert_eq!(tap.b["x"], 0.0);
        assert_eq!(tap.b["y"], 1.0);
        assert_eq!(tap.b["ms"], 10);
        assert!(tap_frame(f32::NAN, 0.5, 50).is_none());

        let drag = drag_frame(0.1, 0.2, 0.8, 0.9, 5000).unwrap();
        assert_eq!(drag.b["kind"], "drag");
        assert_eq!(drag.b["ms"], 2000);

        assert!(scroll_frame(0.5, 0.5, 0.0, 0.0).is_none());
        let sc = scroll_frame(0.5, 0.5, 2.0, -2.0).unwrap();
        assert_eq!(sc.b["kind"], "scroll");
        assert!((sc.b["dx"].as_f64().unwrap() - 0.8).abs() < 1e-6);
        assert!((sc.b["dy"].as_f64().unwrap() + 0.8).abs() < 1e-6);

        assert_eq!(nav_frame("back").unwrap().b["action"], "back");
        assert!(nav_frame("power").is_none());

        assert!(text_frame("\u{0000}\u{001b}").is_none());
        assert_eq!(text_frame("hi\u{0007}!").unwrap().b["text"], "hi!");

        assert_eq!(key_frame("backspace").unwrap().b["key"], "backspace");
        assert_eq!(key_frame("enter").unwrap().b["key"], "enter");
        assert!(key_frame("escape").is_none());
    }
}
