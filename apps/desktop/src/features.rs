//! Turns cleaned feature data from the service into the window's models. Peer
//! data was already sanitised by the feature crates; this only shapes it.

use std::cell::RefCell;
use std::collections::HashMap;
use std::rc::Rc;

use chrono::{Local, TimeZone};
use serde_json::Value;
use slint::{ModelRc, SharedString, VecModel};

use crate::{AppWindow, CallRow};

#[derive(Default)]
struct Phone {
    calls: Option<Vec<CallRow>>,
    calls_denied: bool,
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

pub fn apply(w: &AppWindow, device_id: &str, feature: &str, data: &Value) {
    STATE.with(|s| {
        let mut s = s.borrow_mut();
        let phone = s.phones.entry(device_id.to_string()).or_default();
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
    });
    refresh(w);
}

fn call_row(c: &Value, now: chrono::DateTime<Local>) -> CallRow {
    let (day_offset, clock) = Local
        .timestamp_millis_opt(c["time"].as_i64().unwrap_or(0))
        .single()
        .map(|t| {
            let days = (now.date_naive() - t.date_naive()).num_days().max(0);
            (days as i32, t.format("%H:%M").to_string())
        })
        .unwrap_or_default();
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
    });
}
