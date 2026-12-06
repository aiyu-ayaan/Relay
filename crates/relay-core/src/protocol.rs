//! Wire messages (`development/docs/05-protocol.md`). The handshake hellos
//! travel as plaintext JSON text frames inside TLS; everything after them is
//! one encrypted frame per WebSocket message whose cleartext is either a JSON
//! [`Frame`] or a binary chunk ([`BinHeader`] plus raw bytes).
//!
//! The Android app mirrors these types in Kotlin (`core/.../link/Wire.kt`);
//! keep the two in step when a field changes.

use serde::{Deserialize, Serialize};
use serde_json::Value;

pub const PROTOCOL_VERSION: u32 = 1;
pub const DEFAULT_PORT: u16 = 9437;
/// The dev profile's port, so a dev build never meets an installed one.
pub const DEV_PORT: u16 = 9438;
pub const MDNS_SERVICE: &str = "_relay._tcp.local.";

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum HelloMode {
    /// First contact with a QR token as the pairing secret.
    PairQr,
    /// First contact with a typed code as the pairing secret.
    PairCode,
    /// A device the desktop already trusts.
    Resume,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ClientHello {
    pub v: u32,
    pub mode: HelloMode,
    pub device_id: String,
    pub device_name: String,
    /// Base64url (no padding) X25519 public keys.
    pub static_pk: String,
    pub eph_pk: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum ServerHello {
    Accept {
        v: u32,
        host_id: String,
        host_name: String,
        eph_pk: String,
    },
    Reject {
        reason: RejectReason,
    },
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum RejectReason {
    /// Resume from a device that was forgotten or never paired.
    Unknown,
    /// Pairing attempt while the desktop is not showing a pairing code.
    NotPairing,
    Version,
    Malformed,
    /// Relay is switched off on the desktop; the phone waits instead of retrying in a loop.
    Paused,
}

/// Message type names, `namespace.verb`.
pub mod t {
    pub const HELLO: &str = "hello";
    pub const OK: &str = "ok";
    pub const ERR: &str = "err";
    pub const PING: &str = "ping";
    pub const PONG: &str = "pong";
    pub const BATTERY_STATE: &str = "battery.state";
    pub const FIND_RING: &str = "find.ring";
    pub const FIND_STOP: &str = "find.stop";
    pub const UNPAIR: &str = "unpair";
    pub const REVOKED: &str = "revoked";
    pub const PAUSED: &str = "paused";
}

/// The JSON cleartext of every control frame: `{"t":"share.offer","id":42,"b":{...}}`.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Frame {
    pub t: String,
    /// Request id when an answer is expected.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub id: Option<u64>,
    /// Id of the request this answers.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub re: Option<u64>,
    #[serde(default = "empty")]
    pub b: Value,
}

fn empty() -> Value {
    Value::Object(Default::default())
}

impl Frame {
    pub fn new(t: &str, b: Value) -> Self {
        Self {
            t: t.into(),
            id: None,
            re: None,
            b,
        }
    }

    pub fn request(t: &str, id: u64, b: Value) -> Self {
        Self {
            id: Some(id),
            ..Self::new(t, b)
        }
    }

    pub fn ok(re: u64, b: Value) -> Self {
        Self {
            re: Some(re),
            ..Self::new(t::OK, b)
        }
    }

    pub fn err(re: u64, code: &str, msg: &str) -> Self {
        Self {
            re: Some(re),
            ..Self::new(t::ERR, serde_json::json!({ "code": code, "msg": msg }))
        }
    }

    pub fn to_bytes(&self) -> Vec<u8> {
        serde_json::to_vec(self).expect("a Frame always serializes")
    }

    pub fn body<T: for<'de> Deserialize<'de>>(&self) -> Option<T> {
        serde_json::from_value(self.b.clone()).ok()
    }
}

/// Body of `hello`, the first encrypted frame from each side.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Hello {
    pub proto: u32,
    pub app: String,
    pub os: String,
    pub caps: Vec<String>,
}

/// Body of `battery.state`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct Battery {
    pub level: u8,
    pub charging: bool,
    #[serde(default)]
    pub low: bool,
}

/// Binary cleartext header (decision D6): kind, transfer id, offset; raw bytes follow.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct BinHeader {
    pub kind: u8,
    pub xfer: [u8; 16],
    pub offset: u64,
}

pub const BIN_HEADER_LEN: usize = 25;
pub const MAX_CHUNK: usize = 256 * 1024;

impl BinHeader {
    pub fn encode(&self, payload: &[u8]) -> Vec<u8> {
        let mut v = Vec::with_capacity(BIN_HEADER_LEN + payload.len());
        v.push(self.kind);
        v.extend_from_slice(&self.xfer);
        v.extend_from_slice(&self.offset.to_le_bytes());
        v.extend_from_slice(payload);
        v
    }

    /// Splits a binary cleartext into header and payload; `None` if it is too
    /// short or the payload is larger than one chunk.
    pub fn decode(bytes: &[u8]) -> Option<(Self, &[u8])> {
        if bytes.len() < BIN_HEADER_LEN || bytes.len() - BIN_HEADER_LEN > MAX_CHUNK {
            return None;
        }
        let xfer = bytes[1..17].try_into().ok()?;
        let offset = u64::from_le_bytes(bytes[17..25].try_into().ok()?);
        Some((
            Self {
                kind: bytes[0],
                xfer,
                offset,
            },
            &bytes[BIN_HEADER_LEN..],
        ))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn frame_shape_matches_doc() {
        let f = Frame::request("share.offer", 42, json!({"xfer": "a"}));
        assert_eq!(
            serde_json::to_value(&f).unwrap(),
            json!({"t":"share.offer","id":42,"b":{"xfer":"a"}})
        );
        let ok = Frame::ok(42, json!({}));
        assert_eq!(
            serde_json::to_value(&ok).unwrap(),
            json!({"t":"ok","re":42,"b":{}})
        );
    }

    #[test]
    fn frame_without_body_parses() {
        let f: Frame = serde_json::from_str(r#"{"t":"ping"}"#).unwrap();
        assert_eq!(f.t, "ping");
        assert_eq!(f.b, json!({}));
    }

    #[test]
    fn hello_body_round_trip() {
        let h = Hello {
            proto: 1,
            app: "0.1.0".into(),
            os: "linux".into(),
            caps: vec!["battery".into()],
        };
        let f = Frame::new(t::HELLO, serde_json::to_value(&h).unwrap());
        let back: Frame = serde_json::from_slice(&f.to_bytes()).unwrap();
        assert_eq!(back.body::<Hello>(), Some(h));
    }

    #[test]
    fn hello_mode_and_reject_names() {
        assert_eq!(
            serde_json::to_string(&HelloMode::PairCode).unwrap(),
            "\"pair_code\""
        );
        let r = ServerHello::Reject {
            reason: RejectReason::NotPairing,
        };
        assert_eq!(
            serde_json::to_string(&r).unwrap(),
            r#"{"type":"reject","reason":"not_pairing"}"#
        );
    }

    #[test]
    fn binary_header_round_trip_and_limits() {
        let h = BinHeader {
            kind: 1,
            xfer: [9; 16],
            offset: 1 << 40,
        };
        let enc = h.encode(b"abc");
        assert_eq!(enc.len(), BIN_HEADER_LEN + 3);
        let (back, payload) = BinHeader::decode(&enc).unwrap();
        assert_eq!((back, payload), (h, &b"abc"[..]));
        assert!(BinHeader::decode(&enc[..10]).is_none());
        assert!(BinHeader::decode(&vec![0; BIN_HEADER_LEN + MAX_CHUNK + 1]).is_none());
    }
}
