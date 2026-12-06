//! `clip.set {text}` both ways (doc 05 §5). The desktop sends its clipboard on
//! every change; the phone sends on request (tile, notification action), since
//! Android lets only the foreground app read the clipboard. Text only: images
//! wait for share transfers.

use relay_core::protocol::Frame;
use relay_feature::{Ctx, Feature};
use serde::Deserialize;
use serde_json::json;

pub const SET: &str = "clip.set";
/// Longest clipboard text that travels, in bytes.
pub const MAX_TEXT: usize = 256 * 1024;

#[derive(Deserialize)]
struct Set {
    text: String,
}

fn fits(text: &str) -> bool {
    !text.is_empty() && text.len() <= MAX_TEXT
}

/// `clip.set` for the phone, or `None` when the text is empty or too large.
pub fn set_frame(text: &str) -> Option<Frame> {
    fits(text).then(|| Frame::new(SET, json!({ "text": text })))
}

pub struct Clipboard;

impl Feature for Clipboard {
    fn cap(&self) -> &'static str {
        "clip"
    }

    fn handle(&self, ctx: &Ctx, frame: &Frame) {
        if frame.t != SET {
            return;
        }
        if let Some(s) = frame.body::<Set>()
            && fits(&s.text)
        {
            ctx.emit(self.cap(), json!({ "text": s.text }));
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::sync::mpsc::unbounded_channel;

    #[test]
    fn passes_text_and_drops_empty_or_huge() {
        let (out, _o) = unbounded_channel();
        let (events, mut ev) = unbounded_channel();
        let ctx = Ctx {
            device_id: "p".into(),
            out,
            bin: tokio::sync::mpsc::unbounded_channel().0,
            events,
        };
        Clipboard.handle(&ctx, &Frame::new(SET, json!({"text": "héllo"})));
        assert_eq!(ev.try_recv().unwrap().data["text"], "héllo");
        Clipboard.handle(&ctx, &Frame::new(SET, json!({"text": ""})));
        Clipboard.handle(
            &ctx,
            &Frame::new(SET, json!({"text": "x".repeat(MAX_TEXT + 1)})),
        );
        Clipboard.handle(&ctx, &Frame::new(SET, json!({"mime": "image/png"})));
        assert!(ev.try_recv().is_err());
    }

    #[test]
    fn set_frame_limits() {
        assert!(set_frame("").is_none());
        assert!(set_frame(&"x".repeat(MAX_TEXT + 1)).is_none());
        assert_eq!(set_frame("a").unwrap().t, SET);
    }
}
