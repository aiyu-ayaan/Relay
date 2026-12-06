//! `battery.state {level, charging, low}` from the phone (doc 05 §5). The UI
//! shows it on the device card and notifies once when the phone goes low.

use relay_core::protocol::{Battery as State, Frame};
use relay_feature::{Ctx, Feature};

pub const LOW_LEVEL: u8 = 15;

pub struct Battery;

impl Feature for Battery {
    fn cap(&self) -> &'static str {
        "battery"
    }

    fn handle(&self, ctx: &Ctx, frame: &Frame) {
        if frame.t != relay_core::protocol::t::BATTERY_STATE {
            return;
        }
        // Peer data is untrusted: clamp instead of trusting the number.
        if let Some(s) = frame.body::<State>() {
            let level = s.level.min(100);
            let low = (s.low || level <= LOW_LEVEL) && !s.charging;
            ctx.emit(
                self.cap(),
                serde_json::json!({ "level": level, "charging": s.charging, "low": low }),
            );
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::sync::mpsc::unbounded_channel;

    #[test]
    fn emits_clamped_level() {
        let (out, _o) = unbounded_channel();
        let (events, mut ev) = unbounded_channel();
        let ctx = Ctx {
            device_id: "p".into(),
            out,
            bin: tokio::sync::mpsc::unbounded_channel().0,
            events,
        };
        Battery.handle(
            &ctx,
            &Frame::new(
                "battery.state",
                serde_json::json!({"level": 250, "charging": true}),
            ),
        );
        let e = ev.try_recv().unwrap();
        assert_eq!(e.data["level"], 100);
        assert_eq!(e.data["charging"], true);
        assert_eq!(e.data["low"], false);
        Battery.handle(
            &ctx,
            &Frame::new("battery.state", serde_json::json!({"level": "x"})),
        );
        assert!(ev.try_recv().is_err(), "malformed body is ignored");
    }

    #[test]
    fn marks_low_only_when_not_charging() {
        let (out, _o) = unbounded_channel();
        let (events, mut ev) = unbounded_channel();
        let ctx = Ctx {
            device_id: "p".into(),
            out,
            bin: tokio::sync::mpsc::unbounded_channel().0,
            events,
        };
        Battery.handle(
            &ctx,
            &Frame::new(
                "battery.state",
                serde_json::json!({"level": 15, "charging": false}),
            ),
        );
        assert_eq!(ev.try_recv().unwrap().data["low"], true);

        Battery.handle(
            &ctx,
            &Frame::new(
                "battery.state",
                serde_json::json!({"level": 10, "charging": true, "low": true}),
            ),
        );
        assert_eq!(ev.try_recv().unwrap().data["low"], false);

        Battery.handle(
            &ctx,
            &Frame::new(
                "battery.state",
                serde_json::json!({"level": 50, "charging": false}),
            ),
        );
        assert_eq!(ev.try_recv().unwrap().data["low"], false);
    }
}
