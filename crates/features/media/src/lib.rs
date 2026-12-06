//! `media.players` from the phone and `media.cmd` to it (doc 05 §5): the
//! phone's players, live, controlled from the desktop. Positions come with a
//! rate so the desktop can move the bar without the phone sending every second.

use relay_core::protocol::Frame;
use relay_feature::{Ctx, Feature};
use serde::Deserialize;
use serde_json::{Value, json};

pub const PLAYERS: &str = "media.players";
pub const CMD: &str = "media.cmd";
const MAX_PLAYERS: usize = 8;
/// Base64 JPEG artwork, about 256 px on the phone; anything larger is dropped.
pub const MAX_ART_B64: usize = 256 * 1024;

#[derive(Deserialize)]
struct Players {
    #[serde(default)]
    players: Vec<Player>,
    #[serde(default)]
    denied: bool,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Player {
    id: String,
    #[serde(default)]
    name: String,
    #[serde(default)]
    playing: bool,
    #[serde(default)]
    title: String,
    #[serde(default)]
    artist: String,
    #[serde(default)]
    album: String,
    /// Milliseconds, at the moment the phone sent this.
    #[serde(default)]
    pos: i64,
    #[serde(default)]
    len: i64,
    #[serde(default = "one")]
    rate: f64,
    #[serde(default)]
    can_next: bool,
    #[serde(default)]
    can_prev: bool,
    #[serde(default)]
    can_seek: bool,
    /// Artwork identity; `art` carries the bytes only the first time.
    #[serde(default)]
    art_id: String,
    #[serde(default)]
    art: String,
}

fn one() -> f64 {
    1.0
}

pub struct Media;

impl Feature for Media {
    fn cap(&self) -> &'static str {
        "media"
    }

    fn handle(&self, ctx: &Ctx, frame: &Frame) {
        if frame.t != PLAYERS {
            return;
        }
        let Some(p) = frame.body::<Players>() else {
            return;
        };
        let players: Vec<Value> = p
            .players
            .into_iter()
            .filter_map(clean_player)
            .take(MAX_PLAYERS)
            .collect();
        ctx.emit(
            self.cap(),
            json!({ "players": players, "denied": p.denied }),
        );
    }
}

fn clean_player(p: Player) -> Option<Value> {
    let id = clean(&p.id, 128);
    if id.is_empty() {
        return None;
    }
    let len = p.len.clamp(0, 24 * 3600 * 1000);
    let art_ok = p.art.len() <= MAX_ART_B64
        && p.art
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_');
    Some(json!({
        "id": id,
        "name": clean(&p.name, 64),
        "playing": p.playing,
        "title": clean(&p.title, 128),
        "artist": clean(&p.artist, 128),
        "album": clean(&p.album, 128),
        "pos": p.pos.clamp(0, len.max(0)),
        "len": len,
        "rate": if p.rate.is_finite() { p.rate.clamp(0.0, 4.0) } else { 1.0 },
        "canNext": p.can_next,
        "canPrev": p.can_prev,
        "canSeek": p.can_seek && len > 0,
        "artId": clean(&p.art_id, 64),
        "art": if art_ok { p.art } else { String::new() },
    }))
}

fn clean(s: &str, max: usize) -> String {
    s.chars()
        .filter(|c| !c.is_control())
        .take(max)
        .collect::<String>()
        .trim()
        .to_string()
}

/// `play`, `pause`, `next`, `prev`, or `seek` with `value` in milliseconds.
pub fn cmd_frame(player: &str, cmd: &str, value: Option<i64>) -> Option<Frame> {
    let player = clean(player, 128);
    if player.is_empty() || !matches!(cmd, "play" | "pause" | "next" | "prev" | "seek") {
        return None;
    }
    let mut b = json!({ "player": player, "cmd": cmd });
    if cmd == "seek" {
        b["value"] = value?.max(0).into();
    }
    Some(Frame::new(CMD, b))
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::sync::mpsc::unbounded_channel;

    #[test]
    fn cleans_players() {
        let (out, _) = unbounded_channel();
        let (events, mut ev) = unbounded_channel();
        let ctx = Ctx {
            device_id: "p".into(),
            out,
            bin: tokio::sync::mpsc::unbounded_channel().0,
            events,
        };
        let players = json!({ "players": [
            {"id": "com.music", "title": "Song\u{7}", "pos": 99_000, "len": 60_000, "rate": f64::MAX, "canSeek": true, "artId": "a1", "art": "abc_-"},
            {"id": "", "title": "no id"},
            {"id": "x", "len": 0, "canSeek": true, "art": "<script>"},
        ]});
        Media.handle(&ctx, &Frame::new(PLAYERS, players));
        let d = ev.try_recv().unwrap().data;
        let p = d["players"].as_array().unwrap();
        assert_eq!(p.len(), 2, "players without an id are dropped");
        assert_eq!(p[0]["title"], "Song");
        assert_eq!(p[0]["pos"], 60_000, "position never past the end");
        assert_eq!(p[0]["rate"], 4.0);
        assert_eq!(p[0]["art"], "abc_-");
        assert_eq!(p[1]["canSeek"], false, "no seeking without a length");
        assert_eq!(p[1]["art"], "", "art must be base64");
    }

    #[test]
    fn commands() {
        assert_eq!(
            cmd_frame("com.music", "next", None).unwrap().b["cmd"],
            "next"
        );
        assert_eq!(
            cmd_frame("com.music", "seek", Some(-5)).unwrap().b["value"],
            0
        );
        assert!(cmd_frame("com.music", "seek", None).is_none());
        assert!(cmd_frame("com.music", "volume", Some(1)).is_none());
        assert!(cmd_frame("", "play", None).is_none());
    }
}
