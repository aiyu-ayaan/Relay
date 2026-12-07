//! `screen.*` (doc 05 §5, D12): the phone's screen, view only. The phone
//! encodes H.264 with `MediaCodec` and sends one Annex-B access unit per binary
//! chunk of kind [`KIND`]; this crate hands them to the desktop's decoder sink
//! untouched. The decoder treats them as untrusted (size limits, hard rule 3).

use std::sync::Arc;

use relay_core::protocol::{BinHeader, Frame};
use relay_feature::{Ctx, Feature};
use serde::Deserialize;
use serde_json::json;

pub const START: &str = "screen.start";
pub const STOP: &str = "screen.stop";
pub const STARTED: &str = "screen.started";
pub const STOPPED: &str = "screen.stopped";
/// Binary chunk kind of a video access unit (doc 05 §3).
pub const KIND: u8 = 2;
/// Largest frame size accepted from the phone, per side.
pub const MAX_SIDE: u32 = 4096;
/// Longest side the desktop asks for: enough for a window, cheap to encode.
pub const DEFAULT_MAX: u32 = 1280;

/// Receives `(device_id, presentation time in µs, access unit)`; must not block.
pub type Sink = Arc<dyn Fn(&str, u64, &[u8]) + Send + Sync>;

#[derive(Deserialize)]
struct Started {
    w: u32,
    h: u32,
}

#[derive(Deserialize)]
struct Stopped {
    #[serde(default)]
    reason: String,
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
                ok.then(|| json!({ "op": "started", "w": s.w, "h": s.h }))
            }),
            STOPPED => frame.body::<Stopped>().map(|s| {
                let reason = match s.reason.as_str() {
                    r @ ("denied" | "ended" | "busy") => r,
                    _ => "error",
                };
                json!({ "op": "stopped", "reason": reason })
            }),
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
        screen.handle(&ctx, &Frame::new(STARTED, json!({ "w": 720, "h": 1280 })));
        assert_eq!(ev.try_recv().unwrap().data["h"], 1280);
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
}
