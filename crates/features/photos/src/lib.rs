//! `photos.*` (doc 05 §5): the phone's recent photos as small thumbnails, and
//! the full photo on request, written only into the received-files folder
//! under a cleaned name (hard rule 3).

use std::collections::HashMap;
use std::fs::File;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::Mutex;

use relay_core::protocol::Frame;
use relay_feature::{Ctx, Feature};
use serde::Deserialize;
use serde_json::{Value, json};

pub const RECENT: &str = "photos.recent";
pub const THUMB: &str = "photos.thumb";
pub const GET: &str = "photos.get";
pub const PART: &str = "photos.part";
pub const FAILED: &str = "photos.failed";
const MAX_PHOTOS: usize = 60;
const MAX_THUMB_B64: usize = 128 * 1024;
/// Largest photo accepted; a part past it aborts the download.
pub const MAX_PHOTO: u64 = 100 << 20;

#[derive(Deserialize)]
struct Recent {
    #[serde(default)]
    photos: Vec<Photo>,
    #[serde(default)]
    denied: bool,
    /// Android "Selected photos" access: only what the person picked.
    #[serde(default)]
    partial: bool,
}

#[derive(Deserialize)]
struct Photo {
    id: String,
    #[serde(default)]
    name: String,
    #[serde(default)]
    time: i64,
}

#[derive(Deserialize)]
struct Thumb {
    id: String,
    data: String,
}

#[derive(Deserialize)]
struct Part {
    id: String,
    seq: u32,
    #[serde(default)]
    data: String,
    #[serde(default)]
    last: bool,
    #[serde(default)]
    name: String,
}

#[derive(Deserialize)]
struct Id {
    id: String,
}

struct Download {
    file: File,
    tmp: PathBuf,
    name: String,
    next: u32,
    bytes: u64,
}

pub struct Photos {
    dir: PathBuf,
    downloads: Mutex<HashMap<(String, String), Download>>,
}

impl Photos {
    /// `dir` is the received-files folder; it is created on the first save.
    pub fn new(dir: PathBuf) -> Self {
        Self {
            dir,
            downloads: Mutex::default(),
        }
    }

    fn part(&self, ctx: &Ctx, p: Part) {
        let Some(id) = clean_id(&p.id) else { return };
        let key = (ctx.device_id.clone(), id.clone());
        let mut downloads = self.downloads.lock().unwrap_or_else(|e| e.into_inner());
        if p.seq == 0 {
            if let Some(old) = downloads.remove(&key) {
                let _ = std::fs::remove_file(old.tmp);
            }
            match self.start(&id, &p.name) {
                Ok(d) => {
                    downloads.insert(key.clone(), d);
                }
                Err(e) => {
                    tracing::warn!("photo save: {e}");
                    ctx.emit("photos", json!({ "op": "failed", "id": id }));
                    return;
                }
            }
        }
        let Some(d) = downloads.get_mut(&key) else {
            return;
        };
        let bytes = relay_core::unb64(&p.data);
        let ok = p.seq == d.next
            && bytes
                .as_ref()
                .is_some_and(|b| d.bytes + b.len() as u64 <= MAX_PHOTO)
            && bytes.as_ref().is_some_and(|b| d.file.write_all(b).is_ok());
        if !ok {
            let d = downloads.remove(&key).expect("present");
            let _ = std::fs::remove_file(d.tmp);
            ctx.emit("photos", json!({ "op": "failed", "id": id }));
            return;
        }
        d.next += 1;
        d.bytes += bytes.map_or(0, |b| b.len() as u64);
        if p.last {
            let d = downloads.remove(&key).expect("present");
            let path = unique(&self.dir, &d.name);
            match d.file.sync_all().and_then(|_| std::fs::rename(&d.tmp, &path)) {
                Ok(()) => ctx.emit(
                    "photos",
                    json!({ "op": "saved", "id": id, "path": path.to_string_lossy(), "name": d.name }),
                ),
                Err(e) => {
                    tracing::warn!("photo save: {e}");
                    let _ = std::fs::remove_file(d.tmp);
                    ctx.emit("photos", json!({ "op": "failed", "id": id }));
                }
            }
        }
    }

    fn start(&self, id: &str, name: &str) -> std::io::Result<Download> {
        std::fs::create_dir_all(&self.dir)?;
        let tmp = self.dir.join(format!(".relay-photo-{id}.part"));
        Ok(Download {
            file: File::create(&tmp)?,
            tmp,
            name: safe_name(name, id),
            next: 0,
            bytes: 0,
        })
    }
}

impl Feature for Photos {
    fn cap(&self) -> &'static str {
        "photos"
    }

    fn handle(&self, ctx: &Ctx, frame: &Frame) {
        let data: Option<Value> = match frame.t.as_str() {
            RECENT => frame.body::<Recent>().map(|r| {
                let photos: Vec<_> = r
                    .photos
                    .into_iter()
                    .filter_map(|p| {
                        let id = clean_id(&p.id)?;
                        Some(
                            json!({ "id": id, "name": clean(&p.name, 128), "time": p.time.max(0) }),
                        )
                    })
                    .take(MAX_PHOTOS)
                    .collect();
                json!({ "op": "list", "photos": photos, "denied": r.denied, "partial": r.partial })
            }),
            THUMB => frame.body::<Thumb>().and_then(|t| {
                let id = clean_id(&t.id)?;
                let ok = t.data.len() <= MAX_THUMB_B64
                    && t.data
                        .bytes()
                        .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_');
                ok.then(|| json!({ "op": "thumb", "id": id, "data": t.data }))
            }),
            PART => {
                if let Some(p) = frame.body::<Part>() {
                    self.part(ctx, p);
                }
                None
            }
            FAILED => frame
                .body::<Id>()
                .and_then(|i| clean_id(&i.id))
                .map(|id| json!({ "op": "failed", "id": id })),
            _ => None,
        };
        if let Some(d) = data {
            ctx.emit(self.cap(), d);
        }
    }

    fn disconnected(&self, device_id: &str) {
        let mut downloads = self.downloads.lock().unwrap_or_else(|e| e.into_inner());
        downloads.retain(|(dev, _), d| {
            let keep = dev != device_id;
            if !keep {
                let _ = std::fs::remove_file(&d.tmp);
            }
            keep
        });
    }
}

/// MediaStore ids are numbers; nothing else is accepted (they end up in a temp file name).
fn clean_id(id: &str) -> Option<String> {
    (!id.is_empty() && id.len() <= 20 && id.bytes().all(|b| b.is_ascii_digit()))
        .then(|| id.to_string())
}

fn clean(s: &str, max: usize) -> String {
    s.chars()
        .filter(|c| !c.is_control())
        .take(max)
        .collect::<String>()
        .trim()
        .to_string()
}

/// A file name from the phone, made safe: last path part only, plain characters,
/// no leading dots, not a Windows device name, bounded. Never empty.
pub fn safe_name(name: &str, id: &str) -> String {
    let base = name.rsplit(['/', '\\']).next().unwrap_or_default();
    let mut s: String = base
        .chars()
        .filter(|c| c.is_alphanumeric() || " -_.()".contains(*c))
        .take(120)
        .collect();
    s = s
        .trim_start_matches(['.', ' '])
        .trim_end_matches([' ', '.'])
        .to_string();
    let stem = s.split('.').next().unwrap_or_default().to_ascii_uppercase();
    let reserved = matches!(stem.as_str(), "CON" | "PRN" | "AUX" | "NUL")
        || ((stem.starts_with("COM") || stem.starts_with("LPT")) && stem.len() == 4);
    if s.is_empty() || reserved {
        format!("photo-{id}.jpg")
    } else {
        s
    }
}

/// `dir/name`, or `dir/stem (2).ext` and so on when taken.
fn unique(dir: &Path, name: &str) -> PathBuf {
    let first = dir.join(name);
    if !first.exists() {
        return first;
    }
    let (stem, ext) = match name.rsplit_once('.') {
        Some((s, e)) if !s.is_empty() => (s, format!(".{e}")),
        _ => (name, String::new()),
    };
    (2..)
        .map(|n| dir.join(format!("{stem} ({n}){ext}")))
        .find(|p| !p.exists())
        .expect("unbounded")
}

/// Ask the phone for photo `id`.
pub fn get_frame(id: &str) -> Option<Frame> {
    clean_id(id).map(|id| Frame::new(GET, json!({ "id": id })))
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::sync::mpsc::unbounded_channel;

    #[test]
    fn names() {
        assert_eq!(safe_name("../../etc/passwd", "1"), "passwd");
        assert_eq!(safe_name("C:\\x\\IMG_1.jpg", "1"), "IMG_1.jpg");
        assert_eq!(safe_name("..", "7"), "photo-7.jpg");
        assert_eq!(safe_name(".hidden.jpg", "1"), "hidden.jpg");
        assert_eq!(safe_name("CON.jpg", "3"), "photo-3.jpg");
        assert_eq!(safe_name("a<b>:c|?.png", "1"), "abc.png");
        assert!(get_frame("12/../3").is_none());
    }

    #[test]
    fn saves_in_order_into_the_folder() {
        let dir = std::env::temp_dir().join(format!("relay-photos-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let photos = Photos::new(dir.clone());
        let (out, _) = unbounded_channel();
        let (events, mut ev) = unbounded_channel();
        let ctx = Ctx {
            device_id: "p".into(),
            out,
            events,
        };
        let part = |seq: u32, data: &[u8], last: bool| {
            Frame::new(
                PART,
                json!({ "id": "42", "seq": seq, "data": relay_core::b64(data), "last": last, "name": "../IMG.jpg" }),
            )
        };
        photos.handle(&ctx, &part(0, b"ab", false));
        photos.handle(&ctx, &part(1, b"cd", true));
        let d = ev.try_recv().unwrap().data;
        assert_eq!(d["op"], "saved");
        let path = PathBuf::from(d["path"].as_str().unwrap());
        assert_eq!(path, dir.join("IMG.jpg"));
        assert_eq!(std::fs::read(&path).unwrap(), b"abcd");

        // Same name again gets a new file; a skipped part aborts and leaves nothing behind.
        photos.handle(&ctx, &part(0, b"x", false));
        photos.handle(&ctx, &part(2, b"y", true));
        assert_eq!(ev.try_recv().unwrap().data["op"], "failed");
        assert_eq!(std::fs::read_dir(&dir).unwrap().count(), 1);
        photos.handle(&ctx, &part(0, b"z", true));
        assert_eq!(
            ev.try_recv().unwrap().data["path"],
            dir.join("IMG (2).jpg").to_string_lossy().as_ref()
        );
        let _ = std::fs::remove_dir_all(&dir);
    }
}
