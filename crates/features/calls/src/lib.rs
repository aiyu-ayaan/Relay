//! `calls.recent {calls:[...]}` from the phone and `calls.dial {number}` to it
//! (doc 05 §5). Only call state and commands cross the link: the call itself
//! rings and runs on the phone (hard rule 1).

use relay_core::protocol::Frame;
use relay_feature::{Ctx, Feature};
use serde::Deserialize;
use serde_json::json;

pub const RECENT: &str = "calls.recent";
pub const DIAL: &str = "calls.dial";
pub const STATE: &str = "calls.state";
pub const CMD: &str = "calls.cmd";
/// Desktop to phone: this computer's Bluetooth address and name; `bond` asks the phone to bond now (doc 06 §4).
pub const BT: &str = "calls.bt";
/// Phone to desktop: whether it is bonded to that address, and its own Bluetooth name.
pub const BT_STATUS: &str = "calls.bt_status";
/// Phone to desktop: the person tapped "Continue on computer" on the phone's ongoing-call notification.
/// The phone cannot move call audio itself; the desktop opens Bluetooth SCO (doc 07 §4).
pub const HANDOFF: &str = "calls.handoff";
/// The phone sends at most this many; anything past it is dropped.
pub const MAX_CALLS: usize = 100;
const MAX_TEXT: usize = 64;

#[derive(Deserialize)]
struct Recent {
    calls: Vec<Call>,
    /// The phone has no call-log permission: say so instead of "no calls".
    #[serde(default)]
    denied: bool,
}

#[derive(Deserialize)]
struct Call {
    #[serde(default)]
    number: String,
    #[serde(default)]
    name: String,
    /// `in`, `out`, `missed`, `rejected`.
    #[serde(default)]
    kind: String,
    /// Unix milliseconds.
    #[serde(default)]
    time: i64,
    /// Seconds.
    #[serde(default)]
    dur: u32,
}

#[derive(Deserialize)]
struct State {
    state: String,
    #[serde(default)]
    number: String,
    #[serde(default)]
    name: String,
    #[serde(default)]
    dir: String,
    /// The app carrying an app call (WhatsApp...); absent for a cellular call.
    #[serde(default)]
    app: String,
}

#[derive(Deserialize)]
struct BtStatus {
    bonded: bool,
    #[serde(default)]
    name: String,
}

pub struct Calls;

impl Feature for Calls {
    fn cap(&self) -> &'static str {
        "calls"
    }

    fn handle(&self, ctx: &Ctx, frame: &Frame) {
        if frame.t == STATE {
            if let Some(s) = frame
                .body::<State>()
                .filter(|s| matches!(s.state.as_str(), "ringing" | "offhook" | "idle"))
            {
                let dir = if s.dir == "out" { "out" } else { "in" };
                ctx.emit(
                    self.cap(),
                    json!({ "op": "state", "state": s.state, "number": clean(&s.number), "name": clean(&s.name), "dir": dir, "app": clean(&s.app) }),
                );
            }
            return;
        }
        if frame.t == HANDOFF {
            // Only one direction exists: a computer moves audio back to the phone from its own call window.
            if frame.b["to"] == "desktop" {
                ctx.emit(self.cap(), json!({ "op": "handoff" }));
            }
            return;
        }
        if frame.t == BT_STATUS {
            if let Some(b) = frame.body::<BtStatus>() {
                ctx.emit(
                    self.cap(),
                    json!({ "op": "bt_status", "bonded": b.bonded, "name": clean(&b.name) }),
                );
            }
            return;
        }
        if frame.t != RECENT {
            return;
        }
        let Some(r) = frame.body::<Recent>() else {
            return;
        };
        // Peer data is untrusted: printable, bounded, known kinds only.
        let calls: Vec<_> = r
            .calls
            .into_iter()
            .take(MAX_CALLS)
            .map(|c| {
                let kind = match c.kind.as_str() {
                    "in" | "out" | "missed" | "rejected" => c.kind,
                    _ => "in".into(),
                };
                json!({
                    "number": clean(&c.number),
                    "name": clean(&c.name),
                    "kind": kind,
                    "time": c.time.max(0),
                    "dur": c.dur,
                })
            })
            .collect();
        ctx.emit(
            self.cap(),
            json!({ "op": "recent", "calls": calls, "denied": r.denied }),
        );
    }
}

/// A call that PipeWire's Telephony service reports for a Bluetooth-connected phone
/// (`org.pipewire.Telephony.Call1`, doc 07 §2).
#[derive(Debug, Clone, Default, PartialEq)]
pub struct LocalCall {
    /// `Call1.State`: `incoming`, `dialing`, `alerting`, `active`, `held`, `waiting`, `disconnected`.
    pub state: String,
    /// `LineIdentification`: the caller id the phone gave over HFP.
    pub number: String,
    pub name: String,
}

/// The call the desktop shows: `state` is `ringing`, `offhook` or `idle`, as in `calls.state`.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct ShownCall {
    pub state: String,
    pub number: String,
    pub name: String,
    pub dir: String,
}

/// A `Call1` state as a `calls.state` state; `None` for a call that is over.
pub fn call1_state(state: &str) -> Option<&'static str> {
    match state {
        "incoming" | "waiting" => Some("ringing"),
        "dialing" | "alerting" | "active" | "held" => Some("offhook"),
        _ => None,
    }
}

/// One call from the phone's `calls.state` and the Bluetooth `Call1` objects (doc 07 §4).
/// The phone's state wins while it reports a call; Bluetooth fills in a caller id the phone
/// could not read (no call-log permission) and keeps the call shown when the Relay link is down.
/// A phone has one ringing call at a time, so both sources name the same call.
pub fn merge(phone: &ShownCall, local: &[LocalCall]) -> ShownCall {
    let live: Vec<(&LocalCall, &str)> = local
        .iter()
        .filter_map(|c| call1_state(&c.state).map(|st| (c, st)))
        .collect();
    let digits = |n: &str| n.chars().filter(char::is_ascii_digit).collect::<String>();
    let same = |a: &str, b: &str| {
        let (a, b) = (digits(a), digits(b));
        // Matches "+91 98..." with "098...": compare the last 9 digits.
        !a.is_empty()
            && !b.is_empty()
            && a[a.len().saturating_sub(9)..] == b[b.len().saturating_sub(9)..]
    };
    if phone.state == "ringing" || phone.state == "offhook" {
        let best = live
            .iter()
            .find(|(c, _)| same(&c.number, &phone.number))
            .or_else(|| live.iter().find(|(_, st)| *st == phone.state))
            .filter(|(c, _)| {
                phone.number.is_empty() || c.number.is_empty() || same(&c.number, &phone.number)
            });
        let mut shown = phone.clone();
        if let Some((c, _)) = best {
            if shown.number.is_empty() {
                shown.number = c.number.clone();
            }
            if shown.name.is_empty() {
                shown.name = c.name.clone();
            }
        }
        return shown;
    }
    // Ringing first: a new call needs the person more than one already going.
    match live
        .iter()
        .find(|(_, st)| *st == "ringing")
        .or(live.first())
    {
        Some((c, st)) => ShownCall {
            state: st.to_string(),
            number: c.number.clone(),
            name: c.name.clone(),
            dir: if matches!(c.state.as_str(), "dialing" | "alerting") {
                "out".into()
            } else {
                "in".into()
            },
        },
        None => ShownCall {
            state: "idle".into(),
            ..phone.clone()
        },
    }
}

fn clean(s: &str) -> String {
    s.chars()
        .filter(|c| !c.is_control())
        .take(MAX_TEXT)
        .collect::<String>()
        .trim()
        .to_string()
}

/// Digits with an optional leading `+`; separators people type are dropped.
/// `*` and `#` are refused: a computer must never send MMI/USSD codes to a phone.
pub fn normalise_number(input: &str) -> Option<String> {
    let mut out = String::new();
    for (i, c) in input.trim().chars().enumerate() {
        match c {
            '0'..='9' => out.push(c),
            '+' if i == 0 => out.push(c),
            ' ' | '-' | '(' | ')' | '.' => {}
            _ => return None,
        }
    }
    let digits = out.trim_start_matches('+').len();
    (1..=20).contains(&digits).then_some(out)
}

/// `answer` (on the phone), `decline` or `hangup` for the phone's current call.
pub fn cmd_frame(cmd: &str) -> Option<Frame> {
    matches!(cmd, "answer" | "decline" | "hangup").then(|| Frame::new(CMD, json!({ "cmd": cmd })))
}

/// The `calls.bt` frame: this computer's Bluetooth `mac` and `name`; `bond` asks the phone to bond to it now.
pub fn bt_frame(mac: &str, name: &str, bond: bool) -> Frame {
    Frame::new(BT, json!({ "mac": mac, "name": name, "bond": bond }))
}

/// The `calls.dial` frame, or `None` when the number is not dialable.
pub fn dial_frame(number: &str) -> Option<Frame> {
    normalise_number(number).map(|n| Frame::new(DIAL, json!({ "number": n })))
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::sync::mpsc::unbounded_channel;

    #[test]
    fn numbers() {
        assert_eq!(
            normalise_number("+1 (555) 010-2030").as_deref(),
            Some("+15550102030")
        );
        assert_eq!(normalise_number("112").as_deref(), Some("112"));
        assert!(normalise_number("*#06#").is_none(), "MMI codes are refused");
        assert!(normalise_number("12+3").is_none());
        assert!(normalise_number("tel:123").is_none());
        assert!(normalise_number("").is_none());
        assert!(normalise_number("+").is_none());
        assert!(dial_frame("555 1234").unwrap().b["number"] == "5551234");
    }

    #[test]
    fn bt_status_and_app_calls() {
        let (out, _o) = unbounded_channel();
        let (events, mut ev) = unbounded_channel();
        let ctx = Ctx {
            device_id: "p".into(),
            out,
            bin: tokio::sync::mpsc::unbounded_channel().0,
            events,
        };
        Calls.handle(
            &ctx,
            &Frame::new(BT_STATUS, json!({ "bonded": true, "name": "Pixel\u{7} 9" })),
        );
        let e = ev.try_recv().unwrap().data;
        assert_eq!(
            (e["op"].as_str(), e["bonded"].as_bool(), e["name"].as_str()),
            (Some("bt_status"), Some(true), Some("Pixel 9"))
        );
        Calls.handle(&ctx, &Frame::new(BT_STATUS, json!({ "name": "x" })));
        assert!(ev.try_recv().is_err(), "bonded is required");
        Calls.handle(
            &ctx,
            &Frame::new(
                STATE,
                json!({ "state": "ringing", "name": "Asha", "app": "WhatsApp" }),
            ),
        );
        assert_eq!(ev.try_recv().unwrap().data["app"], "WhatsApp");
        assert_eq!(bt_frame("AA:BB", "pc", true).b["bond"], true);
        Calls.handle(&ctx, &Frame::new(HANDOFF, json!({ "to": "phone" })));
        assert!(ev.try_recv().is_err(), "only a handoff to the desktop");
        Calls.handle(&ctx, &Frame::new(HANDOFF, json!({ "to": "desktop" })));
        assert_eq!(ev.try_recv().unwrap().data["op"], "handoff");
    }

    #[test]
    fn cleans_recent_calls() {
        let (out, _o) = unbounded_channel();
        let (events, mut ev) = unbounded_channel();
        let ctx = Ctx {
            device_id: "p".into(),
            out,
            bin: tokio::sync::mpsc::unbounded_channel().0,
            events,
        };
        let many: Vec<_> = (0..150)
            .map(|i| json!({"number": "1\u{7}23", "name": "A".repeat(200), "kind": "weird", "time": -5, "dur": i}))
            .collect();
        Calls.handle(&ctx, &Frame::new(RECENT, json!({ "calls": many })));
        let e = ev.try_recv().unwrap();
        let calls = e.data["calls"].as_array().unwrap();
        assert_eq!(calls.len(), MAX_CALLS);
        assert_eq!(calls[0]["number"], "123");
        assert_eq!(calls[0]["name"].as_str().unwrap().len(), MAX_TEXT);
        assert_eq!(calls[0]["kind"], "in");
        assert_eq!(calls[0]["time"], 0);
        assert_eq!(e.data["denied"], false);
        Calls.handle(
            &ctx,
            &Frame::new(RECENT, json!({ "calls": [], "denied": true })),
        );
        assert_eq!(ev.try_recv().unwrap().data["denied"], true);
        Calls.handle(&ctx, &Frame::new(RECENT, json!({ "calls": 3 })));
        assert!(ev.try_recv().is_err(), "malformed body is ignored");

        Calls.handle(
            &ctx,
            &Frame::new(
                STATE,
                json!({ "state": "ringing", "number": "555\u{7}1", "dir": "x" }),
            ),
        );
        let s = ev.try_recv().unwrap().data;
        assert_eq!(
            (s["op"].as_str(), s["number"].as_str(), s["dir"].as_str()),
            (Some("state"), Some("5551"), Some("in"))
        );
        Calls.handle(&ctx, &Frame::new(STATE, json!({ "state": "exploded" })));
        assert!(ev.try_recv().is_err(), "unknown states are ignored");
        assert!(cmd_frame("answer").is_some() && cmd_frame("rm").is_none());
    }

    fn shown(state: &str, number: &str, name: &str, dir: &str) -> ShownCall {
        ShownCall {
            state: state.into(),
            number: number.into(),
            name: name.into(),
            dir: dir.into(),
        }
    }

    fn local(state: &str, number: &str) -> LocalCall {
        LocalCall {
            state: state.into(),
            number: number.into(),
            name: String::new(),
        }
    }

    #[test]
    fn merges_phone_state_with_bluetooth_calls() {
        let idle = shown("idle", "", "", "in");
        // Nothing anywhere.
        assert_eq!(merge(&idle, &[]).state, "idle");
        // The phone wins; Bluetooth fills in a number it could not read.
        let m = merge(
            &shown("ringing", "", "", "in"),
            &[local("incoming", "+91 98765 43210")],
        );
        assert_eq!(
            (m.state.as_str(), m.number.as_str()),
            ("ringing", "+91 98765 43210")
        );
        // Same call written two ways keeps the phone's number and name.
        let m = merge(
            &shown("offhook", "09876543210", "Asha", "out"),
            &[local("active", "+919876543210")],
        );
        assert_eq!(m, shown("offhook", "09876543210", "Asha", "out"));
        // A ringing phone next to an active Bluetooth call is a second call: nothing filled in.
        let m = merge(&shown("ringing", "", "", "in"), &[local("active", "555")]);
        assert_eq!(m.number, "");
        // A different number from Bluetooth is not merged in.
        let m = merge(
            &shown("ringing", "111", "", "in"),
            &[local("incoming", "222")],
        );
        assert_eq!(m.number, "111");
        // Link down: Bluetooth alone shows the call, ringing first, over calls that ended.
        let m = merge(
            &idle,
            &[
                local("disconnected", "1"),
                local("active", "2"),
                local("waiting", "3"),
            ],
        );
        assert_eq!(
            (m.state.as_str(), m.number.as_str(), m.dir.as_str()),
            ("ringing", "3", "in")
        );
        assert_eq!(merge(&idle, &[local("alerting", "4")]).dir, "out");
        assert_eq!(merge(&idle, &[local("disconnected", "1")]).state, "idle");
    }
}
