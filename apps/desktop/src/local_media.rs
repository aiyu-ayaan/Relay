//! This computer's players for every online phone (`media.players`, doc 05 §5).
//! UI thread only: the MPRIS watcher hands over each new list through the event loop.

use std::cell::RefCell;
use std::collections::{HashMap, HashSet};

use relay_service::UiCommand;
use serde_json::Value;

#[derive(Default)]
struct State {
    send: Option<Box<dyn Fn(UiCommand)>>,
    players: Vec<Value>,
    /// Online phones, with the art ids each already has this connection.
    phones: HashMap<String, HashSet<String>>,
}

thread_local! {
    static STATE: RefCell<State> = RefCell::default();
}

pub fn init(send: impl Fn(UiCommand) + 'static) {
    STATE.with(|s| s.borrow_mut().send = Some(Box::new(send)));
}

/// A new list from the watcher: send it to every online phone.
pub fn set_players(players: Vec<Value>) {
    STATE.with(|s| {
        let mut s = s.borrow_mut();
        s.players = players;
        let ids: Vec<String> = s.phones.keys().cloned().collect();
        for id in ids {
            send(&mut s, &id);
        }
    });
}

/// Phones online now: a phone that just came online gets the current list, art included.
pub fn set_online(ids: &[String]) {
    STATE.with(|s| {
        let mut s = s.borrow_mut();
        s.phones.retain(|id, _| ids.contains(id));
        for id in ids {
            if !s.phones.contains_key(id) {
                s.phones.insert(id.clone(), HashSet::new());
                send(&mut s, id);
            }
        }
    });
}

fn send(s: &mut State, id: &str) {
    let Some(have) = s.phones.get_mut(id) else {
        return;
    };
    // Artwork bytes go once per connection per art id; later lists carry only the id.
    let list: Vec<Value> = s
        .players
        .iter()
        .map(|p| {
            let mut p = p.clone();
            let art_id = p["artId"].as_str().unwrap_or_default().to_string();
            if art_id.is_empty() || !have.insert(art_id) {
                p["art"] = "".into();
            }
            p
        })
        .collect();
    if let Some(send) = &s.send {
        send(UiCommand::Send(
            id.to_string(),
            relay_feature_media::players_frame(list),
        ));
    }
}
