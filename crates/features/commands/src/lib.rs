//! Run commands and lock (doc 05 §5, hard rule 4). Commands are defined on
//! this computer only; the phone gets `cmd.list {cmds:[{id, name}]}` and sends
//! back `cmd.run {id}`. An id that is not in the list does nothing: a string
//! from the phone never reaches a shell. `lock.now {}` locks the session.

use std::collections::HashMap;
use std::process::{Command as Process, Stdio};
use std::sync::{Mutex, MutexGuard};

use relay_core::protocol::Frame;
use relay_feature::{Ctx, Feature};
use serde::Deserialize;
use serde_json::json;

pub const LIST: &str = "cmd.list";
pub const RUN: &str = "cmd.run";
pub const LOCK_NOW: &str = "lock.now";
pub const MAX_NAME: usize = 64;
pub const MAX_COMMAND: usize = 4096;

/// One command as the person defined it on this computer.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Cmd {
    pub id: i64,
    pub name: String,
    pub command: String,
}

/// Trimmed `(name, command)` if both fit; the desktop checks before saving.
pub fn clean(name: &str, command: &str) -> Option<(String, String)> {
    let (n, c) = (name.trim(), command.trim());
    let ok =
        !n.is_empty() && n.chars().count() <= MAX_NAME && !c.is_empty() && c.len() <= MAX_COMMAND;
    ok.then(|| (n.to_string(), c.to_string()))
}

#[derive(Deserialize)]
struct Run {
    id: i64,
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

pub struct Commands {
    list: Mutex<Vec<Cmd>>,
    links: Mutex<HashMap<String, Ctx>>,
}

impl Commands {
    pub fn new(list: Vec<Cmd>) -> Self {
        Self {
            list: Mutex::new(list),
            links: Mutex::new(HashMap::new()),
        }
    }

    /// Replaces the list and sends it to every connected phone.
    pub fn set(&self, list: Vec<Cmd>) {
        let frame = list_frame(&list);
        *lock(&self.list) = list;
        for ctx in lock(&self.links).values() {
            ctx.send(frame.clone());
        }
    }
}

fn list_frame(list: &[Cmd]) -> Frame {
    let cmds: Vec<_> = list
        .iter()
        .map(|c| json!({ "id": c.id, "name": c.name }))
        .collect();
    Frame::new(LIST, json!({ "cmds": cmds }))
}

impl Feature for Commands {
    fn cap(&self) -> &'static str {
        "cmd"
    }

    fn handle(&self, ctx: &Ctx, frame: &Frame) {
        if frame.t != RUN {
            return;
        }
        let Some(run) = frame.body::<Run>() else {
            return;
        };
        let Some(cmd) = lock(&self.list).iter().find(|c| c.id == run.id).cloned() else {
            tracing::info!("cmd.run for unknown id {} ignored", run.id);
            return;
        };
        let ok = spawn(&cmd.command);
        ctx.emit(
            self.cap(),
            json!({ "op": if ok { "ran" } else { "failed" }, "name": cmd.name }),
        );
    }

    fn connected(&self, ctx: &Ctx) {
        ctx.send(list_frame(&lock(&self.list)));
        lock(&self.links).insert(ctx.device_id.clone(), ctx.clone());
    }

    fn disconnected(&self, device_id: &str) {
        lock(&self.links).remove(device_id);
    }
}

/// Starts the person's own command line in their shell and reaps it on a thread.
fn spawn(command: &str) -> bool {
    #[cfg(windows)]
    let mut p = {
        let mut p = Process::new("cmd");
        p.arg("/C").arg(command);
        p
    };
    #[cfg(not(windows))]
    let mut p = {
        let mut p = Process::new("sh");
        p.arg("-c").arg(command);
        p
    };
    p.stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null());
    match p.spawn() {
        Ok(mut child) => {
            std::thread::spawn(move || {
                let _ = child.wait();
            });
            true
        }
        Err(e) => {
            tracing::warn!("run command: {e}");
            false
        }
    }
}

pub struct Lock;

impl Feature for Lock {
    fn cap(&self) -> &'static str {
        "lock"
    }

    fn handle(&self, ctx: &Ctx, frame: &Frame) {
        if frame.t != LOCK_NOW {
            return;
        }
        let ctx = ctx.clone();
        // loginctl talks to logind over D-Bus: keep it off the runtime's workers.
        std::thread::spawn(move || {
            let ok = lock_session();
            ctx.emit(
                "lock",
                json!({ "op": if ok { "locked" } else { "failed" } }),
            );
        });
    }
}

#[cfg(windows)]
fn lock_session() -> bool {
    // SAFETY: no arguments; fails cleanly when no interactive desktop exists.
    unsafe { windows_sys::Win32::System::Shutdown::LockWorkStation() != 0 }
}

#[cfg(not(windows))]
fn lock_session() -> bool {
    let run = |cmd: &str, args: &[&str]| {
        Process::new(cmd)
            .args(args)
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .status()
            .is_ok_and(|s| s.success())
    };
    // The caller's own session; then the user's graphical session, since autostart and
    // service launches often carry no XDG_SESSION_ID; then the screensaver.
    run("loginctl", &["lock-session"])
        || display_session().is_some_and(|id| run("loginctl", &["lock-session", &id]))
        || run("xdg-screensaver", &["lock"])
}

/// The user's primary graphical session id, from `loginctl show-user <user> -p Display`.
#[cfg(not(windows))]
fn display_session() -> Option<String> {
    let user = std::env::var("USER")
        .or_else(|_| std::env::var("LOGNAME"))
        .ok()?;
    let out = Process::new("loginctl")
        .args(["show-user", &user, "-p", "Display", "--value"])
        .stdin(Stdio::null())
        .stderr(Stdio::null())
        .output()
        .ok()?;
    let id = String::from_utf8(out.stdout).ok()?.trim().to_string();
    // Session ids are short alphanumerics; anything else is not passed on.
    (!id.is_empty() && id.len() <= 32 && id.chars().all(|c| c.is_ascii_alphanumeric()))
        .then_some(id)
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::sync::mpsc::unbounded_channel;

    fn ctx() -> (
        Ctx,
        tokio::sync::mpsc::UnboundedReceiver<Frame>,
        tokio::sync::mpsc::UnboundedReceiver<relay_feature::FeatureEvent>,
    ) {
        let (out, o) = unbounded_channel();
        let (events, ev) = unbounded_channel();
        let ctx = Ctx {
            device_id: "p".into(),
            out,
            bin: unbounded_channel().0,
            events,
        };
        (ctx, o, ev)
    }

    #[test]
    fn sends_names_only_and_resends_on_change() {
        let c = Commands::new(vec![Cmd {
            id: 1,
            name: "Sleep".into(),
            command: "secret-cmd".into(),
        }]);
        let (ctx, mut out, _ev) = ctx();
        c.connected(&ctx);
        let f = out.try_recv().unwrap();
        assert_eq!(f.t, LIST);
        assert_eq!(f.b["cmds"][0]["name"], "Sleep");
        assert!(
            !f.b.to_string().contains("secret-cmd"),
            "command lines never leave the computer"
        );
        c.set(vec![]);
        assert_eq!(out.try_recv().unwrap().b["cmds"], json!([]));
        c.disconnected("p");
        c.set(vec![]);
        assert!(out.try_recv().is_err(), "nothing for a gone phone");
    }

    #[test]
    fn runs_only_known_ids() {
        let c = Commands::new(vec![Cmd {
            id: 7,
            name: "True".into(),
            command: "true".into(),
        }]);
        let (ctx, _out, mut ev) = ctx();
        c.handle(&ctx, &Frame::new(RUN, json!({ "id": 8 })));
        c.handle(&ctx, &Frame::new(RUN, json!({ "id": "rm -rf /" })));
        assert!(
            ev.try_recv().is_err(),
            "unknown or malformed ids do nothing"
        );
        c.handle(&ctx, &Frame::new(RUN, json!({ "id": 7 })));
        let e = ev.try_recv().unwrap();
        assert_eq!(e.data["name"], "True");
        assert_eq!(e.data["op"], "ran");
    }

    #[test]
    fn cleans_names_and_commands() {
        assert_eq!(
            clean("  Sleep ", " systemctl suspend "),
            Some(("Sleep".into(), "systemctl suspend".into()))
        );
        assert_eq!(clean("", "x"), None);
        assert_eq!(clean("x", "  "), None);
        assert_eq!(clean(&"n".repeat(MAX_NAME + 1), "x"), None);
    }
}
