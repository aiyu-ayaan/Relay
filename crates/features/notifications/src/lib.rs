//! `notif.*` (doc 05 §5): the phone's notifications on the desktop. The phone
//! sends `notif.snapshot` on connect and `notif.posted` / `notif.removed` as
//! they happen; the desktop answers with `notif.removed` (dismiss) and
//! `notif.action` (an action button, or a reply).

use relay_core::protocol::Frame;
use relay_feature::{Ctx, Feature};
use serde::Deserialize;
use serde_json::{Value, json};

pub const SNAPSHOT: &str = "notif.snapshot";
pub const POSTED: &str = "notif.posted";
pub const REMOVED: &str = "notif.removed";
pub const ACTION: &str = "notif.action";
/// The desktop keeps at most this many per phone.
pub const MAX_ITEMS: usize = 100;
const MAX_ACTIONS: usize = 3;
const MAX_KEY: usize = 256;
const MAX_REPLY: usize = 1024;

#[derive(Deserialize)]
struct Snapshot {
    #[serde(default)]
    items: Vec<Item>,
    #[serde(default)]
    denied: bool,
}

#[derive(Deserialize)]
struct Item {
    key: String,
    #[serde(default)]
    app: String,
    #[serde(default, rename = "appName")]
    app_name: String,
    #[serde(default)]
    title: String,
    #[serde(default)]
    text: String,
    /// Unix milliseconds.
    #[serde(default)]
    time: i64,
    #[serde(default)]
    actions: Vec<Action>,
    /// An update that should not alert again (Android `FLAG_ONLY_ALERT_ONCE`).
    #[serde(default)]
    silent: bool,
}

#[derive(Deserialize)]
struct Action {
    id: u32,
    #[serde(default)]
    title: String,
    #[serde(default)]
    reply: bool,
}

#[derive(Deserialize)]
struct Key {
    key: String,
}

pub struct Notifications;

impl Feature for Notifications {
    fn cap(&self) -> &'static str {
        "notif"
    }

    fn handle(&self, ctx: &Ctx, frame: &Frame) {
        let data = match frame.t.as_str() {
            SNAPSHOT => frame.body::<Snapshot>().map(|s| {
                let items: Vec<_> = s
                    .items
                    .into_iter()
                    .filter_map(clean_item)
                    .take(MAX_ITEMS)
                    .collect();
                json!({ "op": "snapshot", "items": items, "denied": s.denied })
            }),
            POSTED => frame
                .body::<Item>()
                .and_then(clean_item)
                .map(|item| json!({ "op": "posted", "item": item })),
            REMOVED => frame
                .body::<Key>()
                .and_then(|k| clean_key(&k.key))
                .map(|key| json!({ "op": "removed", "key": key })),
            _ => None,
        };
        if let Some(data) = data {
            ctx.emit(self.cap(), data);
        }
    }
}

/// Peer data is untrusted: printable, bounded, known shape only.
fn clean_item(i: Item) -> Option<Value> {
    let key = clean_key(&i.key)?;
    let title = clean(&i.title, 128);
    let text = clean(&i.text, 1024);
    if title.is_empty() && text.is_empty() {
        return None;
    }
    let actions: Vec<_> = i
        .actions
        .into_iter()
        .take(MAX_ACTIONS)
        .filter_map(|a| {
            let title = clean(&a.title, 32);
            (!title.is_empty()).then(|| json!({ "id": a.id, "title": title, "reply": a.reply }))
        })
        .collect();
    Some(json!({
        "key": key,
        "app": clean(&i.app, 128),
        "appName": clean(&i.app_name, 64),
        "title": title,
        "text": text,
        "time": i.time.max(0),
        "actions": actions,
        "silent": i.silent,
    }))
}

fn clean_key(k: &str) -> Option<String> {
    (!k.is_empty() && k.len() <= MAX_KEY && !k.chars().any(char::is_control)).then(|| k.to_string())
}

/// Control characters become spaces (keeps line breaks readable), then bounded.
fn clean(s: &str, max: usize) -> String {
    s.chars()
        .map(|c| if c.is_control() { ' ' } else { c })
        .take(max)
        .collect::<String>()
        .trim()
        .to_string()
}

/// Dismiss on the phone too.
pub fn dismiss_frame(key: &str) -> Option<Frame> {
    clean_key(key).map(|key| Frame::new(REMOVED, json!({ "key": key })))
}

/// Press action `id`; `reply` is the typed text for a reply action.
pub fn action_frame(key: &str, id: u32, reply: Option<&str>) -> Option<Frame> {
    let key = clean_key(key)?;
    let mut b = json!({ "key": key, "action": id });
    if let Some(r) = reply {
        let r: String = r.trim().chars().take(MAX_REPLY).collect();
        if r.is_empty() {
            return None;
        }
        b["reply"] = r.into();
    }
    Some(Frame::new(ACTION, b))
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::sync::mpsc::unbounded_channel;

    fn ctx() -> (
        Ctx,
        tokio::sync::mpsc::UnboundedReceiver<relay_feature::FeatureEvent>,
    ) {
        // The feature never sends here; a closed `out` is fine.
        let (out, _) = unbounded_channel();
        let (events, ev) = unbounded_channel();
        (
            Ctx {
                device_id: "p".into(),
                out,
                bin: tokio::sync::mpsc::unbounded_channel().0,
                events,
            },
            ev,
        )
    }

    #[test]
    fn cleans_items() {
        let (ctx, mut ev) = ctx();
        let item = json!({"key": "0|a|1", "appName": "Chat\u{7}", "title": "Hi", "text": "a\nb", "time": -1,
            "actions": [{"id": 0, "title": "Reply", "reply": true}, {"id": 1, "title": ""}, {"id": 2, "title": "x"}, {"id": 3, "title": "y"}]});
        Notifications.handle(&ctx, &Frame::new(POSTED, item));
        let d = ev.try_recv().unwrap().data;
        assert_eq!(d["op"], "posted");
        assert_eq!(d["item"]["appName"], "Chat");
        assert_eq!(d["item"]["text"], "a b");
        assert_eq!(d["item"]["time"], 0);
        assert_eq!(
            d["item"]["actions"].as_array().unwrap().len(),
            2,
            "empty titles dropped, at most 3 kept"
        );

        Notifications.handle(
            &ctx,
            &Frame::new(POSTED, json!({"key": "k", "title": "", "text": ""})),
        );
        assert!(ev.try_recv().is_err(), "empty notifications are dropped");
        Notifications.handle(&ctx, &Frame::new(REMOVED, json!({"key": "x".repeat(300)})));
        assert!(ev.try_recv().is_err(), "oversized keys are refused");
        Notifications.handle(
            &ctx,
            &Frame::new(SNAPSHOT, json!({"items": [], "denied": true})),
        );
        assert_eq!(ev.try_recv().unwrap().data["denied"], true);
    }

    #[test]
    fn frames() {
        assert_eq!(dismiss_frame("k").unwrap().b["key"], "k");
        assert!(action_frame("k", 0, Some("  ")).is_none());
        let f = action_frame("k", 2, Some(" ok ")).unwrap();
        assert_eq!(
            (f.b["action"].as_u64(), f.b["reply"].as_str()),
            (Some(2), Some("ok"))
        );
        assert!(action_frame("k", 1, None).unwrap().b.get("reply").is_none());
    }
}
