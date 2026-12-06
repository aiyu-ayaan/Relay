//! `find.ring` / `find.stop` both ways (doc 05 §5). The phone rings on its
//! alarm stream; this computer plays a sound until stopped. The crate only
//! turns frames into `{op: "ring" | "stop"}` events: the desktop owns the sound.

use relay_core::protocol::{Frame, t};
use relay_feature::{Ctx, Feature};

pub struct Find;

impl Feature for Find {
    fn cap(&self) -> &'static str {
        "find"
    }

    fn handle(&self, ctx: &Ctx, frame: &Frame) {
        let op = match frame.t.as_str() {
            t::FIND_RING => "ring",
            t::FIND_STOP => "stop",
            _ => return,
        };
        ctx.emit(self.cap(), serde_json::json!({ "op": op }));
    }
}

/// Ring the phone at full alarm volume, even on silent.
pub fn ring_frame() -> Frame {
    Frame::new(t::FIND_RING, serde_json::json!({}))
}

/// Stop ringing on the other side (sent by whichever side stops first).
pub fn stop_frame() -> Frame {
    Frame::new(t::FIND_STOP, serde_json::json!({}))
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::sync::mpsc::unbounded_channel;

    #[test]
    fn ring_and_stop_become_events() {
        let (events, mut ev) = unbounded_channel();
        let ctx = Ctx {
            device_id: "p".into(),
            out: unbounded_channel().0,
            bin: unbounded_channel().0,
            events,
        };
        Find.handle(&ctx, &ring_frame());
        assert_eq!(ev.try_recv().unwrap().data["op"], "ring");
        Find.handle(&ctx, &stop_frame());
        assert_eq!(ev.try_recv().unwrap().data["op"], "stop");
        Find.handle(&ctx, &Frame::new("find.other", serde_json::json!({})));
        assert!(ev.try_recv().is_err(), "unknown find.* is ignored");
    }
}
