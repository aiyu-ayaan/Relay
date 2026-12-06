//! The seam between the link and the features (decision D10). A feature crate
//! sees frames for its namespace and a way to answer; never the socket, the
//! cipher or the store.

pub mod files;

use relay_core::protocol::{BinHeader, Frame};
use serde_json::Value;
use tokio::sync::mpsc::UnboundedSender;

/// Something a feature wants the UI to know, as data. The desktop UI turns it
/// into words, so every user-visible string stays in `apps/desktop/ui`.
#[derive(Debug, Clone, PartialEq)]
pub struct FeatureEvent {
    pub device_id: String,
    /// The feature's capability name, e.g. `battery`.
    pub feature: &'static str,
    pub data: Value,
}

/// Per-connection handle given to a feature.
#[derive(Clone)]
pub struct Ctx {
    pub device_id: String,
    pub out: UnboundedSender<Frame>,
    /// Binary cleartext (a [`BinHeader`] and its payload), sealed by the same session cipher as frames.
    pub bin: UnboundedSender<Vec<u8>>,
    pub events: UnboundedSender<FeatureEvent>,
}

impl Ctx {
    /// Queue a frame to the phone; dropped silently if the link just closed.
    pub fn send(&self, f: Frame) {
        let _ = self.out.send(f);
    }

    /// Queue one binary chunk; false if the link closed.
    pub fn send_bin(&self, header: BinHeader, payload: &[u8]) -> bool {
        self.bin.send(header.encode(payload)).is_ok()
    }

    pub fn emit(&self, feature: &'static str, data: Value) {
        let _ = self.events.send(FeatureEvent {
            device_id: self.device_id.clone(),
            feature,
            data,
        });
    }
}

pub trait Feature: Send + Sync {
    /// Capability name announced in `hello` and the namespace of its messages.
    fn cap(&self) -> &'static str;

    /// One frame whose `t` starts with `cap() + "."`. Must not block: spawn for slow work.
    fn handle(&self, ctx: &Ctx, frame: &Frame);

    /// The binary chunk kind this feature owns (doc 05 §3), if any.
    fn binary_kind(&self) -> Option<u8> {
        None
    }

    /// One binary chunk of [`Self::binary_kind`]. Must not block.
    fn handle_binary(&self, _ctx: &Ctx, _header: BinHeader, _payload: &[u8]) {}

    fn connected(&self, _ctx: &Ctx) {}

    fn disconnected(&self, _device_id: &str) {}
}

/// `battery.state` belongs to `battery`; `ping` has no namespace.
pub fn namespace(t: &str) -> &str {
    t.split_once('.').map_or(t, |(ns, _)| ns)
}

#[cfg(test)]
mod tests {
    #[test]
    fn namespaces() {
        assert_eq!(super::namespace("battery.state"), "battery");
        assert_eq!(super::namespace("ping"), "ping");
    }
}
