//! Protocol and crypto shared by the Relay desktop service and, over JNI,
//! the Android app.

pub mod crypto;
pub mod protocol;

#[cfg(target_os = "android")]
mod jni_bridge;

use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;

/// Keys and tokens travel as unpadded base64url everywhere (JSON, QR, mDNS TXT).
pub fn b64(bytes: &[u8]) -> String {
    URL_SAFE_NO_PAD.encode(bytes)
}

pub fn unb64(s: &str) -> Option<Vec<u8>> {
    URL_SAFE_NO_PAD.decode(s.trim()).ok()
}

/// What both apps show for a visual key check: the first 6 bytes of
/// SHA-256(public key) as three groups of four hex digits, `D009 71DB 4803`.
pub fn fingerprint(pk: &[u8]) -> String {
    use sha2::{Digest, Sha256};
    let h = Sha256::digest(pk);
    let hex: String = h[..6].iter().map(|b| format!("{b:02X}")).collect();
    format!("{} {} {}", &hex[..4], &hex[4..8], &hex[8..])
}

#[cfg(test)]
mod tests {
    #[test]
    fn fingerprint_shape() {
        let f = super::fingerprint(&[0u8; 32]);
        assert_eq!(f.len(), 14);
        assert_eq!(f, super::fingerprint(&[0u8; 32]));
        assert_ne!(f, super::fingerprint(&[1u8; 32]));
        assert!(f.chars().all(|c| c == ' ' || c.is_ascii_hexdigit()));
    }
}
