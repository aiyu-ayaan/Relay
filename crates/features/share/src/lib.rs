//! `share.*` (doc 05 §5–6): files both ways as sealed binary chunks, with resume;
//! links and text inline. What a phone sends is written only into the
//! received-files folder, under a cleaned name, and never overwrites (hard rule 3).
//!
//! Flow: the sender offers, the receiver accepts from the byte it already has, the
//! sender streams chunks in order and never runs more than [`WINDOW`] ahead of the
//! receiver's last `share.progress`. The receiver finishes when it holds `size`
//! bytes, renames the hidden partial file and answers `share.done`.

use std::collections::HashMap;
use std::fs::{File, OpenOptions};
use std::hash::{Hash, Hasher};
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Condvar, Mutex, MutexGuard};
use std::time::{Duration, SystemTime};

use relay_core::protocol::{BinHeader, Frame, MAX_CHUNK};
use relay_feature::{Ctx, Feature, files};
use serde::Deserialize;
use serde_json::json;

pub const KIND: u8 = 1;
pub const OFFER: &str = "share.offer";
pub const ACCEPT: &str = "share.accept";
pub const DECLINE: &str = "share.decline";
pub const PROGRESS: &str = "share.progress";
pub const DONE: &str = "share.done";
pub const CANCEL: &str = "share.cancel";
/// Most bytes a sender has in flight past the receiver's last progress.
pub const WINDOW: u64 = 8 << 20;
/// The receiver reports progress after this many new bytes, and at the end.
pub const ACK_EVERY: u64 = 1 << 20;
const PARTIAL_PREFIX: &str = ".relay-share-";
const PARTIAL_TTL: Duration = Duration::from_secs(24 * 3600);
const MAX_TEXT: usize = 256 * 1024;
const MAX_URL: usize = 8 * 1024;

type Xfer = [u8; 16];

#[derive(Deserialize)]
struct Offer {
    xfer: String,
    kind: String,
    #[serde(default)]
    name: String,
    #[serde(default)]
    size: u64,
    #[serde(default)]
    url: String,
    #[serde(default)]
    text: String,
}

#[derive(Deserialize)]
struct Ref {
    xfer: String,
    #[serde(default)]
    from: u64,
    #[serde(default)]
    bytes: u64,
}

struct Incoming {
    file: File,
    tmp: PathBuf,
    name: String,
    size: u64,
    got: u64,
    acked: u64,
}

struct Outgoing {
    device: String,
    path: PathBuf,
    name: String,
    size: u64,
    acked: Mutex<u64>,
    wake: Condvar,
    /// Bumped on accept, disconnect and cancel; a sender thread stops once it changes.
    run: AtomicU64,
}

pub struct Share {
    dir: PathBuf,
    incoming: Mutex<HashMap<(String, Xfer), Incoming>>,
    outgoing: Mutex<HashMap<Xfer, Arc<Outgoing>>>,
    links: Mutex<HashMap<String, Ctx>>,
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

pub fn hex(x: &Xfer) -> String {
    x.iter().map(|b| format!("{b:02x}")).collect()
}

fn unhex(s: &str) -> Option<Xfer> {
    if s.len() != 32 {
        return None;
    }
    let mut x = [0u8; 16];
    for (i, b) in x.iter_mut().enumerate() {
        *b = u8::from_str_radix(s.get(2 * i..2 * i + 2)?, 16).ok()?;
    }
    Some(x)
}

/// Only `http` and `https` links from a peer are opened (hard rule 3).
pub fn web_url(url: &str) -> Option<&str> {
    let u = url.trim();
    let lower = u.get(..8).unwrap_or(u).to_ascii_lowercase();
    let ok = (lower.starts_with("https://") || lower.starts_with("http://"))
        && u.len() <= MAX_URL
        && !u.chars().any(|c| c.is_control() || c.is_whitespace());
    ok.then_some(u)
}

fn frame(t: &str, x: &Xfer, extra: serde_json::Value) -> Frame {
    let mut b = json!({ "xfer": hex(x) });
    if let (Some(b), Some(e)) = (b.as_object_mut(), extra.as_object()) {
        b.extend(e.clone());
    }
    Frame::new(t, b)
}

impl Share {
    /// `dir` is the received-files folder; it is created on the first file.
    pub fn new(dir: PathBuf) -> Self {
        Self {
            dir,
            incoming: Mutex::default(),
            outgoing: Mutex::default(),
            links: Mutex::default(),
        }
    }

    /// Offer files to a phone. Each is sent now if the phone is online, or when it next connects.
    pub fn send_files(&self, device_id: &str, paths: Vec<PathBuf>) {
        let ctx = lock(&self.links).get(device_id).cloned();
        for path in paths {
            let Ok(meta) = std::fs::metadata(&path) else {
                continue;
            };
            if !meta.is_file() {
                continue;
            }
            let name = path
                .file_name()
                .map(|n| n.to_string_lossy().into_owned())
                .unwrap_or_default();
            let x: Xfer = relay_core::crypto::random_bytes();
            let out = Arc::new(Outgoing {
                device: device_id.to_owned(),
                path,
                name: name.clone(),
                size: meta.len(),
                acked: Mutex::new(0),
                wake: Condvar::new(),
                run: AtomicU64::new(0),
            });
            lock(&self.outgoing).insert(x, out.clone());
            if let Some(ctx) = &ctx {
                ctx.emit(
                    "share",
                    json!({ "op": "start", "xfer": hex(&x), "dir": "out", "name": name, "size": out.size }),
                );
                ctx.send(offer_frame(&x, &out));
            }
        }
    }

    /// Stop a transfer either way. A cancelled download leaves no partial file.
    pub fn cancel(&self, xfer: &str) {
        let Some(x) = unhex(xfer) else { return };
        let out = lock(&self.outgoing).remove(&x);
        if let Some(o) = out {
            o.stop();
            if let Some(ctx) = lock(&self.links).get(&o.device) {
                ctx.send(frame(CANCEL, &x, json!({})));
                ctx.emit(
                    "share",
                    json!({ "op": "cancelled", "xfer": xfer, "by": "here" }),
                );
            }
        }
        let inc = {
            let mut map = lock(&self.incoming);
            let key = map.keys().find(|(_, k)| *k == x).cloned();
            key.and_then(|k| map.remove(&k).map(|i| (k, i)))
        };
        if let Some((key, i)) = inc {
            let _ = std::fs::remove_file(&i.tmp);
            if let Some(ctx) = lock(&self.links).get(&key.0) {
                ctx.send(frame(CANCEL, &x, json!({})));
                ctx.emit(
                    "share",
                    json!({ "op": "cancelled", "xfer": xfer, "by": "here" }),
                );
            }
        }
    }

    fn offer(&self, ctx: &Ctx, o: Offer) {
        let Some(x) = unhex(&o.xfer) else { return };
        match o.kind.as_str() {
            "url" => match web_url(&o.url) {
                Some(url) => {
                    ctx.emit("share", json!({ "op": "url", "url": url }));
                    ctx.send(frame(DONE, &x, json!({})));
                }
                None => ctx.send(frame(DECLINE, &x, json!({}))),
            },
            "text" if !o.text.is_empty() && o.text.len() <= MAX_TEXT => {
                ctx.emit("share", json!({ "op": "text", "text": o.text }));
                ctx.send(frame(DONE, &x, json!({})));
            }
            "file" => self.offer_file(ctx, x, &o.name, o.size),
            _ => ctx.send(frame(DECLINE, &x, json!({}))),
        }
    }

    fn offer_file(&self, ctx: &Ctx, x: Xfer, name: &str, size: u64) {
        let name = files::safe_name(name).unwrap_or_else(|| "file".into());
        let opened = std::fs::create_dir_all(&self.dir).and_then(|_| {
            prune_partials(&self.dir);
            let tmp = self.dir.join(partial_name(&ctx.device_id, &name, size));
            let file = OpenOptions::new().create(true).append(true).open(&tmp)?;
            let mut have = file.metadata()?.len();
            if have > size {
                file.set_len(0)?;
                have = 0;
            }
            Ok((file, tmp, have))
        });
        let (file, tmp, have) = match opened {
            Ok(v) => v,
            Err(e) => {
                tracing::warn!("share: {e}");
                ctx.send(frame(DECLINE, &x, json!({})));
                return;
            }
        };
        ctx.emit(
            "share",
            json!({ "op": "start", "xfer": hex(&x), "dir": "in", "name": name, "size": size, "bytes": have }),
        );
        let key = (ctx.device_id.clone(), x);
        lock(&self.incoming).insert(
            key.clone(),
            Incoming {
                file,
                tmp,
                name,
                size,
                got: have,
                acked: have,
            },
        );
        ctx.send(frame(ACCEPT, &x, json!({ "from": have })));
        if have == size {
            self.finish(ctx, &key);
        }
    }

    fn chunk(&self, ctx: &Ctx, x: Xfer, offset: u64, data: &[u8]) {
        let key = (ctx.device_id.clone(), x);
        let mut map = lock(&self.incoming);
        let Some(i) = map.get_mut(&key) else { return };
        let ok = offset == i.got
            && i.got + data.len() as u64 <= i.size
            && i.file.write_all(data).is_ok();
        if !ok {
            let i = map.remove(&key).expect("present");
            drop(map);
            let _ = std::fs::remove_file(&i.tmp);
            ctx.send(frame(CANCEL, &x, json!({})));
            ctx.emit("share", json!({ "op": "failed", "xfer": hex(&x) }));
            return;
        }
        i.got += data.len() as u64;
        let done = i.got == i.size;
        if done || i.got - i.acked >= ACK_EVERY {
            i.acked = i.got;
            ctx.send(frame(PROGRESS, &x, json!({ "bytes": i.got })));
            ctx.emit(
                "share",
                json!({ "op": "progress", "xfer": hex(&x), "bytes": i.got }),
            );
        }
        drop(map);
        if done {
            self.finish(ctx, &key);
        }
    }

    fn finish(&self, ctx: &Ctx, key: &(String, Xfer)) {
        let Some(i) = lock(&self.incoming).remove(key) else {
            return;
        };
        let path = files::unique(&self.dir, &i.name);
        match i
            .file
            .sync_all()
            .and_then(|_| std::fs::rename(&i.tmp, &path))
        {
            Ok(()) => {
                ctx.send(frame(DONE, &key.1, json!({})));
                ctx.emit(
                    "share",
                    json!({ "op": "saved", "xfer": hex(&key.1), "path": path.to_string_lossy(), "name": i.name }),
                );
            }
            Err(e) => {
                tracing::warn!("share save: {e}");
                let _ = std::fs::remove_file(&i.tmp);
                ctx.send(frame(CANCEL, &key.1, json!({})));
                ctx.emit("share", json!({ "op": "failed", "xfer": hex(&key.1) }));
            }
        }
    }

    fn accepted(&self, ctx: &Ctx, x: Xfer, from: u64) {
        let Some(o) = lock(&self.outgoing).get(&x).cloned() else {
            return;
        };
        if from > o.size {
            return;
        }
        *lock(&o.acked) = from;
        let run = o.run.fetch_add(1, Ordering::SeqCst) + 1;
        o.wake.notify_all();
        let ctx = ctx.clone();
        let spawned = std::thread::Builder::new()
            .name("share-send".into())
            .spawn(move || {
                if let Err(e) = stream(&ctx, &x, &o, from, run) {
                    tracing::warn!("share send: {e}");
                    ctx.send(frame(CANCEL, &x, json!({})));
                    ctx.emit("share", json!({ "op": "failed", "xfer": hex(&x) }));
                }
            });
        if let Err(e) = spawned {
            tracing::warn!("share send: {e}");
        }
    }

    /// The phone finished (`sent`), declined or cancelled a transfer.
    fn ended(&self, ctx: &Ctx, x: Xfer, op: &str) {
        let out = lock(&self.outgoing).remove(&x);
        if let Some(o) = out {
            o.stop();
            ctx.emit("share", json!({ "op": op, "xfer": hex(&x), "by": "phone" }));
        }
        let inc = lock(&self.incoming).remove(&(ctx.device_id.clone(), x));
        if let Some(i) = inc {
            let _ = std::fs::remove_file(&i.tmp);
            ctx.emit(
                "share",
                json!({ "op": "cancelled", "xfer": hex(&x), "by": "phone" }),
            );
        }
    }
}

impl Outgoing {
    fn stop(&self) {
        self.run.fetch_add(1, Ordering::SeqCst);
        self.wake.notify_all();
    }
}

fn offer_frame(x: &Xfer, o: &Outgoing) -> Frame {
    frame(
        OFFER,
        x,
        json!({ "kind": "file", "name": o.name, "size": o.size }),
    )
}

/// Sends `o` from byte `from`, at most [`WINDOW`] ahead of the receiver. Returns
/// quietly when `run` is superseded (disconnect, cancel or a new accept).
fn stream(ctx: &Ctx, x: &Xfer, o: &Outgoing, from: u64, run: u64) -> std::io::Result<()> {
    let mut f = File::open(&o.path)?;
    f.seek(SeekFrom::Start(from))?;
    let mut buf = vec![0u8; MAX_CHUNK];
    let mut off = from;
    while off < o.size {
        {
            let mut acked = lock(&o.acked);
            while off - *acked >= WINDOW && o.run.load(Ordering::SeqCst) == run {
                acked = o
                    .wake
                    .wait_timeout(acked, Duration::from_secs(1))
                    .unwrap_or_else(|e| e.into_inner())
                    .0;
            }
        }
        if o.run.load(Ordering::SeqCst) != run {
            return Ok(());
        }
        let want = MAX_CHUNK.min((o.size - off) as usize);
        let n = f.read(&mut buf[..want])?;
        if n == 0 {
            return Err(std::io::Error::other("file shrank while sending"));
        }
        let h = BinHeader {
            kind: KIND,
            xfer: *x,
            offset: off,
        };
        if !ctx.send_bin(h, &buf[..n]) {
            return Ok(());
        }
        off += n as u64;
    }
    Ok(())
}

/// One hidden partial file per (device, name, size), so a re-sent file resumes (doc 05 §6).
fn partial_name(device: &str, name: &str, size: u64) -> String {
    let mut h = std::collections::hash_map::DefaultHasher::new();
    (device, name, size).hash(&mut h);
    format!("{PARTIAL_PREFIX}{:016x}.part", h.finish())
}

/// Partial files untouched for a day are given up.
fn prune_partials(dir: &Path) {
    let Ok(rd) = std::fs::read_dir(dir) else {
        return;
    };
    for e in rd.flatten() {
        let old = e
            .metadata()
            .and_then(|m| m.modified())
            .ok()
            .and_then(|t| SystemTime::now().duration_since(t).ok())
            .is_some_and(|age| age > PARTIAL_TTL);
        if old && e.file_name().to_string_lossy().starts_with(PARTIAL_PREFIX) {
            let _ = std::fs::remove_file(e.path());
        }
    }
}

impl Feature for Share {
    fn cap(&self) -> &'static str {
        "share"
    }

    fn binary_kind(&self) -> Option<u8> {
        Some(KIND)
    }

    fn handle(&self, ctx: &Ctx, f: &Frame) {
        if f.t == OFFER {
            if let Some(o) = f.body::<Offer>() {
                self.offer(ctx, o);
            }
            return;
        }
        let Some(r) = f.body::<Ref>() else { return };
        let Some(x) = unhex(&r.xfer) else { return };
        match f.t.as_str() {
            ACCEPT => self.accepted(ctx, x, r.from),
            PROGRESS => {
                let out = lock(&self.outgoing).get(&x).cloned();
                if let Some(o) = out {
                    let bytes = r.bytes.min(o.size);
                    *lock(&o.acked) = bytes;
                    o.wake.notify_all();
                    ctx.emit(
                        "share",
                        json!({ "op": "progress", "xfer": hex(&x), "bytes": bytes }),
                    );
                }
            }
            DONE => self.ended(ctx, x, "sent"),
            DECLINE => self.ended(ctx, x, "declined"),
            CANCEL => self.ended(ctx, x, "cancelled"),
            _ => {}
        }
    }

    fn handle_binary(&self, ctx: &Ctx, h: BinHeader, payload: &[u8]) {
        self.chunk(ctx, h.xfer, h.offset, payload);
    }

    fn connected(&self, ctx: &Ctx) {
        lock(&self.links).insert(ctx.device_id.clone(), ctx.clone());
        // Files waiting for this phone are offered again; it answers with what it already has.
        for (x, o) in lock(&self.outgoing).iter() {
            if o.device == ctx.device_id {
                ctx.emit(
                    "share",
                    json!({ "op": "start", "xfer": hex(x), "dir": "out", "name": o.name, "size": o.size }),
                );
                ctx.send(offer_frame(x, o));
            }
        }
    }

    fn disconnected(&self, device_id: &str) {
        lock(&self.links).remove(device_id);
        for o in lock(&self.outgoing).values() {
            if o.device == device_id {
                o.stop();
            }
        }
        // Partial files stay on disk for resume; only the open handles go.
        lock(&self.incoming).retain(|(dev, _), _| dev != device_id);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use relay_feature::FeatureEvent;
    use tokio::sync::mpsc::{UnboundedReceiver, unbounded_channel};

    struct Peer {
        ctx: Ctx,
        out: UnboundedReceiver<Frame>,
        bin: UnboundedReceiver<Vec<u8>>,
        ev: UnboundedReceiver<FeatureEvent>,
    }

    fn peer() -> Peer {
        let (out, o) = unbounded_channel();
        let (bin, b) = unbounded_channel();
        let (events, ev) = unbounded_channel();
        Peer {
            ctx: Ctx {
                device_id: "phone".into(),
                out,
                bin,
                events,
            },
            out: o,
            bin: b,
            ev,
        }
    }

    fn tmpdir(tag: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("relay-share-{tag}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        d
    }

    fn offer(x: &Xfer, name: &str, size: u64) -> Frame {
        frame(
            OFFER,
            x,
            json!({ "kind": "file", "name": name, "size": size }),
        )
    }

    fn chunk(s: &Share, p: &Peer, x: &Xfer, off: u64, data: &[u8]) {
        let h = BinHeader {
            kind: KIND,
            xfer: *x,
            offset: off,
        };
        s.handle_binary(&p.ctx, h, data);
    }

    fn last_op(p: &mut Peer) -> serde_json::Value {
        let mut last = serde_json::Value::Null;
        while let Ok(e) = p.ev.try_recv() {
            last = e.data;
        }
        last
    }

    #[test]
    fn receives_into_the_folder_under_a_clean_free_name() {
        let dir = tmpdir("rx");
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(dir.join("a.txt"), b"mine").unwrap();
        let s = Share::new(dir.clone());
        let mut p = peer();
        let x = [1; 16];
        s.handle(&p.ctx, &offer(&x, "../../a.txt", 6));
        let acc = p.out.try_recv().unwrap();
        assert_eq!((acc.t.as_str(), acc.b["from"].as_u64()), (ACCEPT, Some(0)));
        chunk(&s, &p, &x, 0, b"abc");
        chunk(&s, &p, &x, 3, b"def");
        assert_eq!(p.out.try_recv().unwrap().b["bytes"], 6);
        assert_eq!(p.out.try_recv().unwrap().t, DONE);
        let saved = last_op(&mut p);
        assert_eq!(saved["op"], "saved");
        assert_eq!(
            saved["path"],
            dir.join("a (2).txt").to_string_lossy().as_ref()
        );
        assert_eq!(std::fs::read(dir.join("a (2).txt")).unwrap(), b"abcdef");
        assert_eq!(
            std::fs::read(dir.join("a.txt")).unwrap(),
            b"mine",
            "never overwritten"
        );
        assert_eq!(
            std::fs::read_dir(&dir).unwrap().count(),
            2,
            "no partial left"
        );
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn resumes_after_a_drop_and_refuses_out_of_order() {
        let dir = tmpdir("resume");
        let s = Share::new(dir.clone());
        let mut p = peer();
        s.handle(&p.ctx, &offer(&[2; 16], "v.bin", 4));
        p.out.try_recv().unwrap();
        chunk(&s, &p, &[2; 16], 0, b"ab");
        s.disconnected("phone");

        // Same file offered again under a new transfer id: accepted from byte 2.
        let x = [3; 16];
        s.connected(&p.ctx);
        s.handle(&p.ctx, &offer(&x, "v.bin", 4));
        assert_eq!(p.out.try_recv().unwrap().b["from"], 2);
        chunk(&s, &p, &x, 2, b"cd");
        assert_eq!(std::fs::read(dir.join("v.bin")).unwrap(), b"abcd");

        // A gap aborts and removes the partial file.
        let y = [4; 16];
        s.handle(&p.ctx, &offer(&y, "w.bin", 4));
        chunk(&s, &p, &y, 1, b"x");
        assert_eq!(last_op(&mut p)["op"], "failed");
        let left: Vec<_> = std::fs::read_dir(&dir)
            .unwrap()
            .flatten()
            .map(|e| e.file_name())
            .collect();
        assert_eq!(left, vec![std::ffi::OsString::from("v.bin")]);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn opens_only_web_links() {
        assert_eq!(
            web_url(" https://example.com/a?b=c "),
            Some("https://example.com/a?b=c")
        );
        assert_eq!(web_url("HTTP://x.org"), Some("HTTP://x.org"));
        for bad in [
            "file:///etc/passwd",
            "javascript:alert(1)",
            "relay://pair",
            "https://a b",
            "ftp://x",
        ] {
            assert_eq!(web_url(bad), None, "{bad}");
        }
        let s = Share::new(tmpdir("url"));
        let mut p = peer();
        s.handle(
            &p.ctx,
            &frame(
                OFFER,
                &[5; 16],
                json!({ "kind": "url", "url": "file:///etc/shadow" }),
            ),
        );
        assert_eq!(p.out.try_recv().unwrap().t, DECLINE);
        assert!(p.ev.try_recv().is_err());
    }

    #[test]
    fn sends_in_chunks_within_the_window() {
        let dir = tmpdir("tx");
        std::fs::create_dir_all(&dir).unwrap();
        let path = dir.join("big.bin");
        let data: Vec<u8> = (0..(MAX_CHUNK * 2 + 10)).map(|i| i as u8).collect();
        std::fs::write(&path, &data).unwrap();
        let s = Share::new(dir.clone());
        let mut p = peer();
        s.connected(&p.ctx);
        s.send_files("phone", vec![path]);
        let off = p.out.try_recv().unwrap();
        assert_eq!(
            (off.t.as_str(), off.b["size"].as_u64()),
            (OFFER, Some(data.len() as u64))
        );
        let x = unhex(off.b["xfer"].as_str().unwrap()).unwrap();

        // Resume from byte 10: the rest arrives in order.
        s.handle(&p.ctx, &frame(ACCEPT, &x, json!({ "from": 10 })));
        let mut got = data[..10].to_vec();
        while got.len() < data.len() {
            let c = p.bin.blocking_recv().unwrap();
            let (h, payload) = BinHeader::decode(&c).unwrap();
            assert_eq!((h.kind, h.xfer, h.offset), (KIND, x, got.len() as u64));
            got.extend_from_slice(payload);
        }
        assert_eq!(got, data);
        s.handle(&p.ctx, &frame(DONE, &x, json!({})));
        assert_eq!(last_op(&mut p)["op"], "sent");
        assert!(lock(&s.outgoing).is_empty());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn reports_a_phone_decline_or_cancel_as_such() {
        let dir = tmpdir("ended");
        std::fs::create_dir_all(&dir).unwrap();
        let path = dir.join("a.txt");
        std::fs::write(&path, b"hi").unwrap();
        let s = Share::new(dir.clone());
        let mut p = peer();
        s.connected(&p.ctx);
        for (t, op) in [(DECLINE, "declined"), (CANCEL, "cancelled")] {
            s.send_files("phone", vec![path.clone()]);
            let x = unhex(p.out.try_recv().unwrap().b["xfer"].as_str().unwrap()).unwrap();
            s.handle(&p.ctx, &frame(t, &x, json!({})));
            let e = last_op(&mut p);
            assert_eq!(
                (e["op"].as_str(), e["by"].as_str()),
                (Some(op), Some("phone"))
            );
        }
        assert!(lock(&s.outgoing).is_empty());
        let _ = std::fs::remove_dir_all(&dir);
    }
}
