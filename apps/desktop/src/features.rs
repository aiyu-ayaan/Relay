//! Turns cleaned feature data from the service into the window's models. Peer
//! data was already sanitised by the feature crates; this only shapes it.

use std::cell::RefCell;
use std::collections::HashMap;
use std::rc::Rc;

use chrono::{Local, TimeZone};
use serde_json::Value;
use slint::{ModelRc, SharedString, VecModel};

use crate::{AppWindow, CallRow, NotifAction, NotifRow};

#[derive(Default)]
struct Phone {
    calls: Option<Vec<CallRow>>,
    calls_denied: bool,
    /// Newest first, with the phone's post time for ordering.
    notifs: Option<Vec<(i64, NotifRow)>>,
    notifs_denied: bool,
}

#[derive(Default)]
struct State {
    phones: HashMap<String, Phone>,
    /// The online phone the pages show, and its name.
    current: Option<(String, String)>,
}

thread_local! {
    static STATE: RefCell<State> = RefCell::default();
}

/// The phone the pages show; `None` when no phone is online.
pub fn current_phone() -> Option<(String, String)> {
    STATE.with(|s| s.borrow().current.clone())
}

/// Called on every link snapshot: picks the first online phone and drops data of phones that left.
pub fn set_online(w: &AppWindow, online: &[(String, String)]) {
    STATE.with(|s| {
        let mut s = s.borrow_mut();
        s.phones.retain(|id, _| online.iter().any(|(o, _)| o == id));
        s.current = online.first().cloned();
    });
    refresh(w);
}

/// A new notification worth a desktop popup: `(title, text)`.
pub type Popup = Option<(String, String)>;

pub fn apply(w: &AppWindow, device_id: &str, feature: &str, data: &Value) -> Popup {
    let popup = STATE.with(|s| {
        let mut s = s.borrow_mut();
        let phone = s.phones.entry(device_id.to_string()).or_default();
        if feature == "notif" {
            return notif(phone, data);
        }
        if feature == "calls" {
            phone.calls_denied = data["denied"].as_bool().unwrap_or(false);
            let now = Local::now();
            phone.calls = Some(
                data["calls"]
                    .as_array()
                    .map(|a| a.iter().map(|c| call_row(c, now)).collect())
                    .unwrap_or_default(),
            );
        }
        None
    });
    refresh(w);
    popup
}

fn notif(phone: &mut Phone, data: &Value) -> Popup {
    let now = Local::now();
    match data["op"].as_str() {
        Some("snapshot") => {
            phone.notifs_denied = data["denied"].as_bool().unwrap_or(false);
            let mut items: Vec<_> = data["items"]
                .as_array()
                .map(|a| a.iter().map(|n| notif_row(n, now)).collect())
                .unwrap_or_default();
            items.sort_by_key(|n| std::cmp::Reverse(n.0));
            phone.notifs = Some(items);
            None
        }
        Some("posted") => {
            let n = &data["item"];
            let row = notif_row(n, now);
            let list = phone.notifs.get_or_insert_with(Vec::new);
            let update = list.iter().any(|(_, r)| r.key == row.1.key);
            list.retain(|(_, r)| r.key != row.1.key);
            let popup = (!(update && n["silent"].as_bool().unwrap_or(false)))
                .then(|| (row.1.title.to_string(), row.1.text.to_string()));
            list.push(row);
            list.sort_by_key(|n| std::cmp::Reverse(n.0));
            list.truncate(relay_feature_notifications::MAX_ITEMS);
            popup
        }
        Some("removed") => {
            let key = data["key"].as_str().unwrap_or_default();
            if let Some(list) = phone.notifs.as_mut() {
                list.retain(|(_, r)| r.key != key);
            }
            None
        }
        _ => None,
    }
}

fn notif_row(n: &Value, now: chrono::DateTime<Local>) -> (i64, NotifRow) {
    let time = n["time"].as_i64().unwrap_or(0);
    let (day_offset, clock) = when(time, now);
    let actions: Vec<_> = n["actions"]
        .as_array()
        .map(|a| {
            a.iter()
                .map(|a| NotifAction {
                    id: a["id"].as_i64().unwrap_or(0) as i32,
                    title: s(&a["title"]),
                    reply: a["reply"].as_bool().unwrap_or(false),
                })
                .collect()
        })
        .unwrap_or_default();
    let row = NotifRow {
        key: s(&n["key"]),
        app_name: s(&n["appName"]),
        title: s(&n["title"]),
        text: s(&n["text"]),
        day_offset,
        clock: clock.into(),
        actions: ModelRc::from(Rc::new(VecModel::from(actions))),
    };
    (time, row)
}

/// Days before today and the local `HH:MM` of a Unix-millisecond time.
fn when(ms: i64, now: chrono::DateTime<Local>) -> (i32, String) {
    Local
        .timestamp_millis_opt(ms)
        .single()
        .map(|t| {
            let days = (now.date_naive() - t.date_naive()).num_days().max(0);
            (days as i32, t.format("%H:%M").to_string())
        })
        .unwrap_or_default()
}

/// Keys of the shown phone's notifications (for Clear all).
pub fn notif_keys() -> Vec<String> {
    STATE.with(|s| {
        let s = s.borrow();
        s.current
            .as_ref()
            .and_then(|(id, _)| s.phones.get(id))
            .and_then(|p| p.notifs.as_ref())
            .map(|l| l.iter().map(|(_, r)| r.key.to_string()).collect())
            .unwrap_or_default()
    })
}

fn call_row(c: &Value, now: chrono::DateTime<Local>) -> CallRow {
    let (day_offset, clock) = when(c["time"].as_i64().unwrap_or(0), now);
    CallRow {
        number: s(&c["number"]),
        name: s(&c["name"]),
        kind: s(&c["kind"]),
        day_offset,
        clock: clock.into(),
        seconds: c["dur"].as_u64().unwrap_or(0).min(i32::MAX as u64) as i32,
    }
}

fn s(v: &Value) -> SharedString {
    v.as_str().unwrap_or_default().into()
}

fn refresh(w: &AppWindow) {
    STATE.with(|s| {
        let s = s.borrow();
        let (name, phone) = match &s.current {
            Some((id, name)) => (name.clone(), s.phones.get(id)),
            None => (String::new(), None),
        };
        w.set_phone_online(s.current.is_some());
        w.set_phone_name(name.into());
        w.set_calls_known(phone.is_some_and(|p| p.calls.is_some()));
        w.set_calls_denied(phone.is_some_and(|p| p.calls_denied));
        let calls = phone.and_then(|p| p.calls.clone()).unwrap_or_default();
        w.set_calls(ModelRc::from(Rc::new(VecModel::from(calls))));
        w.set_notifs_known(phone.is_some_and(|p| p.notifs.is_some()));
        w.set_notifs_denied(phone.is_some_and(|p| p.notifs_denied));
        let notifs: Vec<_> = phone
            .and_then(|p| p.notifs.as_ref())
            .map(|l| l.iter().map(|(_, r)| r.clone()).collect())
            .unwrap_or_default();
        w.set_notifs(ModelRc::from(Rc::new(VecModel::from(notifs))));
    });
}
