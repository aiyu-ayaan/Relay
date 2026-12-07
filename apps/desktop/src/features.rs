//! Turns cleaned feature data from the service into the window's models. Peer
//! data was already sanitised by the feature crates; this only shapes it.

use std::cell::RefCell;
use std::collections::{HashMap, HashSet};
use std::rc::Rc;
use std::sync::Arc;

use chrono::{Local, TimeZone};
use serde_json::Value;
use slint::{ComponentHandle, ModelRc, SharedString, VecModel};

use std::path::PathBuf;

use crate::notify::{DecodedIcon, PopupIcon};
use crate::{AppRow, AppWindow, CallRow, NotifAction, NotifRow, PhotoRow, PlayerRow, TransferRow};

const MAX_NOTIF_ICONS: usize = 128;

#[derive(Default)]
struct Phone {
    calls: Option<Vec<CallRow>>,
    calls_denied: bool,
    /// Newest first, with the phone's post time and icon id for ordering and async icon hydration.
    notifs: Option<Vec<(i64, String, NotifRow)>>,
    notifs_denied: bool,
    players: Option<Vec<PlayerRow>>,
    media_denied: bool,
    /// `(state, number, name, dir, app)` of the phone's current call; `app` is empty for a cellular call.
    call: (
        String,
        SharedString,
        SharedString,
        SharedString,
        SharedString,
    ),
    photos: Option<Vec<PhotoRow>>,
    photos_denied: bool,
    photos_partial: bool,
    thumbs: HashMap<String, slint::Image>,
    /// Photos already saved on this computer: a second click opens the file.
    saved: HashMap<String, PathBuf>,
    /// Launcher apps as `(package, label)`, sorted by the phone.
    apps: Option<Vec<(String, String)>>,
    apps_can_open: bool,
    app_icons: HashMap<String, slint::Image>,
}

#[derive(Default)]
struct State {
    phones: HashMap<String, Phone>,
    /// The online phone the pages show, and its name.
    current: Option<(String, String)>,
    /// Decoded artwork by the phone's art id; the phone sends the bytes once per connection.
    art: HashMap<String, slint::Image>,
    /// File transfers of this session, newest first, with their byte totals.
    transfers: Vec<(TransferRow, u64)>,
    /// Decoded notification icons by `iconId` (cached for both panel rows and popups).
    notif_icons: HashMap<String, (slint::Image, Arc<DecodedIcon>)>,
    /// Icon ids currently being decoded off the UI thread.
    pending_notif_icons: HashSet<String>,
    /// The Apps page search, lower-cased.
    apps_query: String,
    /// Calls PipeWire Telephony reports over Bluetooth, merged with the phone's `calls.state`.
    local_calls: Vec<relay_feature_calls::LocalCall>,
}

/// `(state, number, name, dir, app)` to show: the phone's call merged with the Bluetooth calls.
/// App calls (WhatsApp...) never ride HFP, so they show as the phone sent them.
fn shown_call(
    phone: Option<&Phone>,
    local: &[relay_feature_calls::LocalCall],
) -> (
    String,
    SharedString,
    SharedString,
    SharedString,
    SharedString,
) {
    let call = phone.map(|p| p.call.clone()).unwrap_or_default();
    if !call.4.is_empty() {
        return call;
    }
    let m = relay_feature_calls::merge(
        &relay_feature_calls::ShownCall {
            state: if call.0.is_empty() {
                "idle".into()
            } else {
                call.0
            },
            number: call.1.into(),
            name: call.2.into(),
            dir: call.3.into(),
        },
        local,
    );
    (
        m.state,
        m.number.into(),
        m.name.into(),
        m.dir.into(),
        call.4,
    )
}

/// New Bluetooth calls from the watcher: the state to act on when the shown call changed.
pub fn set_local_calls(
    w: &AppWindow,
    calls: Vec<relay_feature_calls::LocalCall>,
) -> Option<String> {
    let (before, after) = STATE.with(|s| {
        let mut s = s.borrow_mut();
        let current = s.current.as_ref().map(|(id, _)| id.clone());
        let before = shown_call(
            current.as_ref().and_then(|id| s.phones.get(id)),
            &s.local_calls,
        )
        .0;
        s.local_calls = calls;
        let after = shown_call(
            current.as_ref().and_then(|id| s.phones.get(id)),
            &s.local_calls,
        )
        .0;
        (before, after)
    });
    refresh(w);
    (before != after).then_some(after)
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

/// What the window should do after a feature update.
pub enum Effect {
    None,
    /// A new notification: `(title, text, icon)` for a desktop popup.
    Popup(String, String, Option<PopupIcon>),
    /// A photo landed in the received-files folder: open it.
    Saved(PathBuf, String),
    Failed,
    /// The phone's call state changed: `ringing`, `offhook` or `idle`.
    Call(String),
    /// The phone answered `calls.bt`: bonded to this computer or not, and its Bluetooth name.
    BtStatus(bool, String),
    /// A shared file arrived, or one finished sending: its name.
    FileReceived(String),
    FileSent(String),
    FileFailed,
    /// A web link from the phone (already checked to be http or https).
    OpenUrl(String),
    /// Text shared from the phone.
    Text(String),
    /// `screen.started` / `screen.stopped` / `screen.control`: `(op, width, height, reason, control)`.
    Screen(String, u32, u32, String, bool),
    /// The phone could not open an app: `(reason, label)`, reason `overlay`, `gone` or `blocked`.
    AppFailed(String, String),
    /// The phone controlling one of this computer's players: `(player, cmd, value)`.
    MediaCmd(String, String, Option<i64>),
}

pub fn apply(w: &AppWindow, device_id: &str, feature: &str, data: &Value) -> Effect {
    if feature == "media" && data["op"] == "cmd" {
        return Effect::MediaCmd(
            data["player"].as_str().unwrap_or_default().into(),
            data["cmd"].as_str().unwrap_or_default().into(),
            data["value"].as_i64(),
        );
    }
    // Transfers update often (each MiB): touch only their model, not every page's.
    if feature == "share" {
        return STATE.with(|s| {
            let mut s = s.borrow_mut();
            let effect = share(&mut s.transfers, data);
            set_transfers(w, &s.transfers);
            effect
        });
    }
    if feature == "screen" {
        let px = |k: &str| data[k].as_u64().unwrap_or(0) as u32;
        return Effect::Screen(
            owned(&data["op"]),
            px("w"),
            px("h"),
            owned(&data["reason"]),
            data["control"].as_bool().unwrap_or(false),
        );
    }
    // Icons arrive one per frame: touch only the Apps model.
    if feature == "apps" {
        return STATE.with(|s| {
            let mut s = s.borrow_mut();
            let s = &mut *s;
            let phone = s.phones.entry(device_id.to_string()).or_default();
            let effect = apps(phone, data);
            if s.current.as_ref().is_some_and(|(id, _)| id == device_id) {
                set_apps(w, Some(&*phone), &s.apps_query);
            }
            effect
        });
    }
    let mut to_decode: Vec<(String, String)> = Vec::new();
    let effect = STATE.with(|s| {
        let mut s = s.borrow_mut();
        if feature == "notif" {
            let s = &mut *s;
            let phone = s.phones.entry(device_id.to_string()).or_default();
            return notif(
                phone,
                data,
                &s.notif_icons,
                &mut s.pending_notif_icons,
                &mut to_decode,
            );
        }
        // Few and small: copied so the phone entry can stay borrowed mutably below.
        let local_calls = s.local_calls.clone();
        let phone = s.phones.entry(device_id.to_string()).or_default();
        if feature == "photos" {
            return photos(phone, data);
        }
        if feature == "media" {
            let s = &mut *s;
            let phone = s.phones.entry(device_id.to_string()).or_default();
            phone.media_denied = data["denied"].as_bool().unwrap_or(false);
            phone.players = Some(
                data["players"]
                    .as_array()
                    .map(|a| a.iter().map(|p| player_row(p, &mut s.art)).collect())
                    .unwrap_or_default(),
            );
            w.set_media_elapsed(0);
            return Effect::None;
        }
        if feature == "calls" && data["op"] == "state" {
            let state = data["state"].as_str().unwrap_or("idle").to_string();
            phone.call = (
                state.clone(),
                self::s(&data["number"]),
                self::s(&data["name"]),
                self::s(&data["dir"]),
                self::s(&data["app"]),
            );
            return Effect::Call(shown_call(Some(&*phone), &local_calls).0);
        }
        if feature == "calls" && data["op"] == "bt_status" {
            return Effect::BtStatus(
                data["bonded"].as_bool().unwrap_or(false),
                data["name"].as_str().unwrap_or_default().into(),
            );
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
        Effect::None
    });
    refresh(w);
    if !to_decode.is_empty() {
        let weak = w.as_weak();
        std::thread::spawn(move || {
            let decoded: Vec<(String, Option<DecodedIcon>)> = to_decode
                .into_iter()
                .map(|(id, b64)| {
                    let icon = crate::notify::decode_png_icon(&b64);
                    (id, icon)
                })
                .collect();
            let _ = weak.upgrade_in_event_loop(move |w| finish_notif_icons(&w, decoded));
        });
    }
    effect
}

const MAX_TRANSFERS: usize = 50;

fn share(list: &mut Vec<(TransferRow, u64)>, data: &Value) -> Effect {
    let xfer = data["xfer"].as_str().unwrap_or_default();
    let find =
        |list: &mut Vec<(TransferRow, u64)>| list.iter_mut().position(|(r, _)| r.xfer == xfer);
    let bytes = data["bytes"].as_u64().unwrap_or(0);
    match data["op"].as_str() {
        Some("url") => return Effect::OpenUrl(data["url"].as_str().unwrap_or_default().into()),
        Some("text") => return Effect::Text(data["text"].as_str().unwrap_or_default().into()),
        Some("start") => {
            let size = data["size"].as_u64().unwrap_or(0);
            if let Some(i) = find(list) {
                list.remove(i);
            }
            let row = TransferRow {
                xfer: xfer.into(),
                name: s(&data["name"]),
                incoming: data["dir"] == "in",
                done: human_size(bytes).into(),
                size: human_size(size).into(),
                progress: if size == 0 {
                    0.0
                } else {
                    bytes as f32 / size as f32
                },
                state: 0,
                path: SharedString::new(),
            };
            list.insert(0, (row, size));
            list.truncate(MAX_TRANSFERS);
        }
        Some(op) => {
            let Some(i) = find(list) else {
                return Effect::None;
            };
            let (r, size) = &mut list[i];
            match op {
                "progress" => {
                    r.done = human_size(bytes).into();
                    r.progress = if *size == 0 {
                        1.0
                    } else {
                        bytes as f32 / *size as f32
                    };
                }
                "saved" => {
                    r.state = 1;
                    r.path = s(&data["path"]);
                    return Effect::FileReceived(r.name.to_string());
                }
                "sent" => {
                    r.state = 1;
                    return Effect::FileSent(r.name.to_string());
                }
                "failed" => {
                    r.state = 2;
                    return Effect::FileFailed;
                }
                "cancelled" => r.state = if data["by"] == "phone" { 4 } else { 3 },
                "declined" => r.state = 5,
                _ => {}
            }
        }
        None => {}
    }
    Effect::None
}

fn set_transfers(w: &AppWindow, list: &[(TransferRow, u64)]) {
    let rows: Vec<_> = list.iter().map(|(r, _)| r.clone()).collect();
    w.set_transfers(ModelRc::from(Rc::new(VecModel::from(rows))));
}

/// Bytes as the person reads them: "980 KB", "3.2 MB". Units are symbols, not words.
fn human_size(n: u64) -> String {
    const UNITS: [&str; 5] = ["B", "KB", "MB", "GB", "TB"];
    let mut v = n as f64;
    let mut u = 0;
    while v >= 1000.0 && u < UNITS.len() - 1 {
        v /= 1000.0;
        u += 1;
    }
    if u == 0 || v >= 100.0 {
        format!("{v:.0} {}", UNITS[u])
    } else {
        format!("{v:.1} {}", UNITS[u])
    }
}

fn finish_notif_icons(w: &AppWindow, decoded: Vec<(String, Option<DecodedIcon>)>) {
    let mut updated = false;
    STATE.with(|s| {
        let mut s = s.borrow_mut();
        for (icon_id, icon) in decoded {
            s.pending_notif_icons.remove(&icon_id);
            let Some(icon) = icon else {
                continue;
            };
            let buf = slint::SharedPixelBuffer::<slint::Rgba8Pixel>::clone_from_slice(
                &icon.rgba,
                icon.width,
                icon.height,
            );
            let img = slint::Image::from_rgba8(buf);
            if s.notif_icons.len() >= MAX_NOTIF_ICONS {
                s.notif_icons.clear();
            }
            s.notif_icons
                .insert(icon_id.clone(), (img.clone(), Arc::new(icon)));
            for phone in s.phones.values_mut() {
                if let Some(list) = phone.notifs.as_mut() {
                    for (_, row_icon_id, row) in list.iter_mut() {
                        if *row_icon_id == icon_id {
                            row.has_icon = true;
                            row.icon = img.clone();
                            updated = true;
                        }
                    }
                }
            }
        }
    });
    if updated {
        refresh(w);
    }
}

fn photos(phone: &mut Phone, data: &Value) -> Effect {
    let id = data["id"].as_str().unwrap_or_default();
    let set_state = |phone: &mut Phone, state: i32| {
        if let Some(r) = phone.photos.iter_mut().flatten().find(|r| r.id == id) {
            r.state = state;
        }
    };
    match data["op"].as_str() {
        Some("list") => {
            phone.photos_denied = data["denied"].as_bool().unwrap_or(false);
            phone.photos_partial = data["partial"].as_bool().unwrap_or(false);
            let old: HashMap<_, _> = phone
                .photos
                .take()
                .unwrap_or_default()
                .into_iter()
                .map(|r| (r.id.to_string(), r.state))
                .collect();
            let rows = data["photos"]
                .as_array()
                .map(|a| {
                    a.iter()
                        .map(|p| {
                            let id = p["id"].as_str().unwrap_or_default();
                            let thumb = phone.thumbs.get(id).cloned();
                            PhotoRow {
                                id: id.into(),
                                name: s(&p["name"]),
                                has_thumb: thumb.is_some(),
                                thumb: thumb.unwrap_or_default(),
                                state: if phone.saved.contains_key(id) {
                                    2
                                } else {
                                    old.get(id).copied().unwrap_or(0)
                                },
                            }
                        })
                        .collect()
                })
                .unwrap_or_default();
            phone.photos = Some(rows);
            Effect::None
        }
        Some("thumb") => {
            if let Some(img) = data["data"].as_str().and_then(decode_jpeg) {
                if let Some(r) = phone.photos.iter_mut().flatten().find(|r| r.id == id) {
                    r.has_thumb = true;
                    r.thumb = img.clone();
                }
                phone.thumbs.insert(id.to_string(), img);
            }
            Effect::None
        }
        Some("saved") => {
            let path = PathBuf::from(data["path"].as_str().unwrap_or_default());
            phone.saved.insert(id.to_string(), path.clone());
            set_state(phone, 2);
            Effect::Saved(path, data["name"].as_str().unwrap_or_default().to_string())
        }
        Some("failed") => {
            set_state(phone, 0);
            Effect::Failed
        }
        _ => Effect::None,
    }
}

fn apps(phone: &mut Phone, data: &Value) -> Effect {
    let pkg = data["pkg"].as_str().unwrap_or_default();
    match data["op"].as_str() {
        Some("list") => {
            phone.apps_can_open = data["canOpen"].as_bool().unwrap_or(false);
            phone.apps = Some(
                data["apps"]
                    .as_array()
                    .map(|a| {
                        a.iter()
                            .map(|x| (owned(&x["pkg"]), owned(&x["label"])))
                            .collect()
                    })
                    .unwrap_or_default(),
            );
            Effect::None
        }
        Some("icon") => {
            if let Some(img) = data["data"].as_str().and_then(decode_png) {
                phone.app_icons.insert(pkg.to_string(), img);
            }
            Effect::None
        }
        Some("failed") => Effect::AppFailed(
            owned(&data["reason"]),
            app_label(phone, pkg).unwrap_or_else(|| pkg.to_string()),
        ),
        _ => Effect::None,
    }
}

fn owned(v: &Value) -> String {
    v.as_str().unwrap_or_default().to_string()
}

fn app_label(phone: &Phone, pkg: &str) -> Option<String> {
    phone
        .apps
        .iter()
        .flatten()
        .find(|(p, _)| p == pkg)
        .map(|(_, l)| l.clone())
}

fn set_apps(w: &AppWindow, phone: Option<&Phone>, query: &str) {
    w.set_apps_known(phone.is_some_and(|p| p.apps.is_some()));
    w.set_apps_can_open(phone.is_some_and(|p| p.apps_can_open));
    let all = phone.and_then(|p| p.apps.as_ref());
    w.set_apps_total(all.map_or(0, |a| a.len()) as i32);
    let rows: Vec<AppRow> = all
        .into_iter()
        .flatten()
        .filter(|(pkg, label)| {
            query.is_empty() || label.to_lowercase().contains(query) || pkg.contains(query)
        })
        .map(|(pkg, label)| {
            let icon = phone.and_then(|p| p.app_icons.get(pkg)).cloned();
            AppRow {
                pkg: pkg.into(),
                label: label.into(),
                has_icon: icon.is_some(),
                icon: icon.unwrap_or_default(),
            }
        })
        .collect();
    w.set_apps(ModelRc::from(Rc::new(VecModel::from(rows))));
}

/// The Apps page search changed.
pub fn apps_search(w: &AppWindow, query: &str) {
    STATE.with(|s| {
        let mut s = s.borrow_mut();
        s.apps_query = query.trim().to_lowercase();
        let phone = s.current.as_ref().and_then(|(id, _)| s.phones.get(id));
        set_apps(w, phone, &s.apps_query);
    });
}

/// The saved file for photo `id` of the shown phone, if it is still there.
pub fn saved_photo(id: &str) -> Option<PathBuf> {
    STATE.with(|s| {
        let s = s.borrow();
        let (cur, _) = s.current.as_ref()?;
        s.phones
            .get(cur)?
            .saved
            .get(id)
            .filter(|p| p.exists())
            .cloned()
    })
}

/// Mark photo `id` as being saved (spinner) until the phone answers.
pub fn photo_saving(w: &AppWindow, id: &str) {
    STATE.with(|s| {
        let mut s = s.borrow_mut();
        let Some((cur, _)) = s.current.clone() else {
            return;
        };
        if let Some(r) = s
            .phones
            .get_mut(&cur)
            .and_then(|p| p.photos.as_mut())
            .and_then(|l| l.iter_mut().find(|r| r.id == id))
        {
            r.state = 1;
        }
    });
    refresh(w);
}

fn notif(
    phone: &mut Phone,
    data: &Value,
    icons: &HashMap<String, (slint::Image, Arc<DecodedIcon>)>,
    pending: &mut HashSet<String>,
    to_decode: &mut Vec<(String, String)>,
) -> Effect {
    let now = Local::now();
    match data["op"].as_str() {
        Some("snapshot") => {
            phone.notifs_denied = data["denied"].as_bool().unwrap_or(false);
            let mut items: Vec<_> = data["items"]
                .as_array()
                .map(|a| {
                    a.iter()
                        .map(|n| notif_row(n, now, icons, pending, to_decode))
                        .collect()
                })
                .unwrap_or_default();
            items.sort_by_key(|n| std::cmp::Reverse(n.0));
            phone.notifs = Some(items);
            Effect::None
        }
        Some("posted") => {
            let n = &data["item"];
            let row = notif_row(n, now, icons, pending, to_decode);
            let list = phone.notifs.get_or_insert_with(Vec::new);
            let update = list.iter().any(|(_, _, r)| r.key == row.2.key);
            list.retain(|(_, _, r)| r.key != row.2.key);
            let popup = if update && n["silent"].as_bool().unwrap_or(false) {
                Effect::None
            } else {
                let popup_icon = if !row.1.is_empty() {
                    if let Some((_, rgba)) = icons.get(&row.1) {
                        Some(PopupIcon::Cached(rgba.clone()))
                    } else {
                        n["icon"]
                            .as_str()
                            .filter(|b| !b.is_empty())
                            .map(|b| PopupIcon::EncodedPng(b.to_string()))
                    }
                } else {
                    None
                };
                Effect::Popup(row.2.title.to_string(), row.2.text.to_string(), popup_icon)
            };
            list.push(row);
            list.sort_by_key(|n| std::cmp::Reverse(n.0));
            list.truncate(relay_feature_notifications::MAX_ITEMS);
            popup
        }
        Some("removed") => {
            let key = data["key"].as_str().unwrap_or_default();
            if let Some(list) = phone.notifs.as_mut() {
                list.retain(|(_, _, r)| r.key != key);
            }
            Effect::None
        }
        _ => Effect::None,
    }
}

fn notif_row(
    n: &Value,
    now: chrono::DateTime<Local>,
    icons: &HashMap<String, (slint::Image, Arc<DecodedIcon>)>,
    pending: &mut HashSet<String>,
    to_decode: &mut Vec<(String, String)>,
) -> (i64, String, NotifRow) {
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
    let icon_id = n["iconId"].as_str().unwrap_or_default().to_string();
    let cached = (!icon_id.is_empty())
        .then(|| icons.get(&icon_id).map(|(img, _)| img.clone()))
        .flatten();
    if cached.is_none()
        && !icon_id.is_empty()
        && let Some(b64) = n["icon"].as_str().filter(|b| !b.is_empty())
        && pending.insert(icon_id.clone())
    {
        to_decode.push((icon_id.clone(), b64.to_string()));
    }
    let row = NotifRow {
        key: s(&n["key"]),
        app_name: s(&n["appName"]),
        title: s(&n["title"]),
        text: s(&n["text"]),
        day_offset,
        clock: clock.into(),
        actions: ModelRc::from(Rc::new(VecModel::from(actions))),
        has_icon: cached.is_some(),
        icon: cached.unwrap_or_default(),
    };
    (time, icon_id, row)
}

fn player_row(p: &Value, art: &mut HashMap<String, slint::Image>) -> PlayerRow {
    let art_id = p["artId"].as_str().unwrap_or_default();
    if !art_id.is_empty()
        && !art.contains_key(art_id)
        && let Some(img) = p["art"].as_str().and_then(decode_jpeg)
    {
        // shortcut: drop the whole cache when full; an LRU is not worth it for a handful of players.
        if art.len() >= 32 {
            art.clear();
        }
        art.insert(art_id.to_string(), img);
    }
    let image = art.get(art_id).cloned();
    let ms = |v: &Value| v.as_i64().unwrap_or(0).clamp(0, i32::MAX as i64) as i32;
    PlayerRow {
        id: s(&p["id"]),
        name: s(&p["name"]),
        title: s(&p["title"]),
        artist: s(&p["artist"]),
        album: s(&p["album"]),
        playing: p["playing"].as_bool().unwrap_or(false),
        pos: ms(&p["pos"]),
        len: ms(&p["len"]),
        rate: p["rate"].as_f64().unwrap_or(1.0) as f32,
        can_next: p["canNext"].as_bool().unwrap_or(false),
        can_prev: p["canPrev"].as_bool().unwrap_or(false),
        can_seek: p["canSeek"].as_bool().unwrap_or(false),
        has_art: image.is_some(),
        art: image.unwrap_or_default(),
    }
}

/// An app icon: a small PNG from the phone, decoded with hard size limits.
fn decode_png(b64: &str) -> Option<slint::Image> {
    use image::{ImageFormat, ImageReader, Limits};
    let bytes = relay_core::unb64(b64)?;
    let mut r = ImageReader::with_format(std::io::Cursor::new(bytes), ImageFormat::Png);
    let mut limits = Limits::default();
    limits.max_image_width = Some(256);
    limits.max_image_height = Some(256);
    limits.max_alloc = Some(4 << 20);
    r.limits(limits);
    let rgba = r.decode().ok()?.to_rgba8();
    let buf = slint::SharedPixelBuffer::<slint::Rgba8Pixel>::clone_from_slice(
        rgba.as_raw(),
        rgba.width(),
        rgba.height(),
    );
    Some(slint::Image::from_rgba8(buf))
}

/// Artwork or a thumbnail: a small JPEG. Peer bytes, so the decoder gets hard size limits.
fn decode_jpeg(b64: &str) -> Option<slint::Image> {
    use image::{ImageFormat, ImageReader, Limits};
    let bytes = relay_core::unb64(b64)?;
    let mut r = ImageReader::with_format(std::io::Cursor::new(bytes), ImageFormat::Jpeg);
    let mut limits = Limits::default();
    limits.max_image_width = Some(1024);
    limits.max_image_height = Some(1024);
    limits.max_alloc = Some(16 << 20);
    r.limits(limits);
    let rgba = r.decode().ok()?.to_rgba8();
    let buf = slint::SharedPixelBuffer::<slint::Rgba8Pixel>::clone_from_slice(
        rgba.as_raw(),
        rgba.width(),
        rgba.height(),
    );
    Some(slint::Image::from_rgba8(buf))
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
            .map(|l| l.iter().map(|(_, _, r)| r.key.to_string()).collect())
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
            .map(|l| l.iter().map(|(_, _, r)| r.clone()).collect())
            .unwrap_or_default();
        w.set_notifs(ModelRc::from(Rc::new(VecModel::from(notifs))));
        w.set_media_known(phone.is_some_and(|p| p.players.is_some()));
        w.set_media_denied(phone.is_some_and(|p| p.media_denied));
        let players = phone.and_then(|p| p.players.clone()).unwrap_or_default();
        w.set_media_playing(players.iter().any(|p| p.playing));
        w.set_players(ModelRc::from(Rc::new(VecModel::from(players))));
        let call = shown_call(phone, &s.local_calls);
        w.set_call_state(if call.0.is_empty() {
            "idle".into()
        } else {
            call.0.into()
        });
        w.set_call_number(call.1);
        w.set_call_name(call.2);
        w.set_call_dir(call.3);
        w.set_call_app(call.4);
        w.set_photos_known(phone.is_some_and(|p| p.photos.is_some()));
        w.set_photos_denied(phone.is_some_and(|p| p.photos_denied));
        w.set_photos_partial(phone.is_some_and(|p| p.photos_partial));
        let photos = phone.and_then(|p| p.photos.clone()).unwrap_or_default();
        w.set_photos(ModelRc::from(Rc::new(VecModel::from(photos))));
        set_transfers(w, &s.transfers);
        set_apps(w, phone, &s.apps_query);
    });
}

#[cfg(test)]
mod tests {
    #[test]
    fn sizes() {
        assert_eq!(super::human_size(0), "0 B");
        assert_eq!(super::human_size(999), "999 B");
        assert_eq!(super::human_size(3_200_000), "3.2 MB");
        assert_eq!(super::human_size(150_000_000), "150 MB");
    }
}
