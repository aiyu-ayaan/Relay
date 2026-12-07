//! `apps.*` (doc 05 §5, D12): the phone's launcher apps and their icons, and
//! `apps.open` to start one on the phone. Package names and labels come from
//! the peer: checked and cleaned here (hard rule 3).

use relay_core::protocol::Frame;
use relay_feature::{Ctx, Feature};
use serde::Deserialize;
use serde_json::{Value, json};

pub const LIST: &str = "apps.list";
pub const ICON: &str = "apps.icon";
pub const OPEN: &str = "apps.open";
pub const FAILED: &str = "apps.failed";
const MAX_APPS: usize = 500;
const MAX_ICON_B64: usize = 64 * 1024;

#[derive(Deserialize)]
struct List {
    #[serde(default)]
    apps: Vec<App>,
    #[serde(default, rename = "canOpen")]
    can_open: bool,
}

#[derive(Deserialize)]
struct App {
    pkg: String,
    #[serde(default)]
    label: String,
}

#[derive(Deserialize)]
struct Icon {
    pkg: String,
    data: String,
}

#[derive(Deserialize)]
struct Failed {
    pkg: String,
    #[serde(default)]
    reason: String,
}

pub struct Apps;

impl Feature for Apps {
    fn cap(&self) -> &'static str {
        "apps"
    }

    fn handle(&self, ctx: &Ctx, frame: &Frame) {
        let data: Option<Value> = match frame.t.as_str() {
            LIST => frame.body::<List>().map(|l| {
                let apps: Vec<_> = l
                    .apps
                    .into_iter()
                    .filter(|a| valid_pkg(&a.pkg))
                    .take(MAX_APPS)
                    .map(|a| {
                        let label = clean(&a.label, 64);
                        let label = if label.is_empty() {
                            a.pkg.clone()
                        } else {
                            label
                        };
                        json!({ "pkg": a.pkg, "label": label })
                    })
                    .collect();
                json!({ "op": "list", "apps": apps, "canOpen": l.can_open })
            }),
            ICON => frame.body::<Icon>().and_then(|i| {
                let ok = valid_pkg(&i.pkg)
                    && i.data.len() <= MAX_ICON_B64
                    && i.data
                        .bytes()
                        .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_');
                ok.then(|| json!({ "op": "icon", "pkg": i.pkg, "data": i.data }))
            }),
            FAILED => frame.body::<Failed>().and_then(|f| {
                let reason = match f.reason.as_str() {
                    r @ ("overlay" | "gone") => r,
                    _ => "blocked",
                };
                valid_pkg(&f.pkg).then(|| json!({ "op": "failed", "pkg": f.pkg, "reason": reason }))
            }),
            _ => None,
        };
        if let Some(d) = data {
            ctx.emit(self.cap(), d);
        }
    }
}

/// An Android package name: dot-separated Java identifiers, at most 255 bytes.
fn valid_pkg(p: &str) -> bool {
    !p.is_empty()
        && p.len() <= 255
        && p.split('.').all(|seg| {
            seg.bytes().next().is_some_and(|b| b.is_ascii_alphabetic())
                && seg.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_')
        })
}

fn clean(s: &str, max: usize) -> String {
    s.chars()
        .filter(|c| !c.is_control())
        .take(max)
        .collect::<String>()
        .trim()
        .to_string()
}

/// Ask the phone to open app `pkg`.
pub fn open_frame(pkg: &str) -> Option<Frame> {
    valid_pkg(pkg).then(|| Frame::new(OPEN, json!({ "pkg": pkg })))
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::sync::mpsc::unbounded_channel;

    #[test]
    fn cleans_the_list() {
        assert!(valid_pkg("com.whatsapp"));
        assert!(valid_pkg("org.x_y.App2"));
        assert!(!valid_pkg("com..x"));
        assert!(!valid_pkg("../etc"));
        assert!(!valid_pkg("1com.x"));
        assert!(open_frame("com.x;rm").is_none());

        let (out, _) = unbounded_channel();
        let (events, mut ev) = unbounded_channel();
        let ctx = Ctx {
            device_id: "p".into(),
            out,
            bin: unbounded_channel().0,
            events,
        };
        let list = Frame::new(
            LIST,
            json!({ "apps": [
                { "pkg": "com.a", "label": " Maps\u{7} " },
                { "pkg": "bad pkg", "label": "x" },
                { "pkg": "com.b", "label": "" },
            ], "canOpen": true }),
        );
        Apps.handle(&ctx, &list);
        let d = ev.try_recv().unwrap().data;
        assert_eq!(d["canOpen"], true);
        assert_eq!(
            d["apps"],
            json!([{ "pkg": "com.a", "label": "Maps" }, { "pkg": "com.b", "label": "com.b" }])
        );

        Apps.handle(
            &ctx,
            &Frame::new(ICON, json!({ "pkg": "com.a", "data": "a+b" })),
        );
        Apps.handle(
            &ctx,
            &Frame::new(FAILED, json!({ "pkg": "com.a", "reason": "<script>" })),
        );
        assert_eq!(ev.try_recv().unwrap().data["reason"], "blocked");
    }
}
