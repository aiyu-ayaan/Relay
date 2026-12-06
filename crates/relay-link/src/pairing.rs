//! The one-time secret a phone needs to pair: a QR token or a typed code
//! (doc 06 §2), from Switchboard `pairing.rs`.

use std::time::{Duration, Instant};

use relay_core::crypto::{code_psk, random_bytes};

pub const TTL: Duration = Duration::from_secs(300);
pub const MAX_FAILURES: u8 = 5;
/// No 0/O, 1/I/L: the code is read off a screen and typed on a phone.
pub const ALPHABET: &[u8] = b"ABCDEFGHJKMNPQRSTUVWXYZ23456789";

pub struct Pairing {
    pub token: [u8; 32],
    pub code: String,
    pub expires: Instant,
    pub failures: u8,
}

impl Pairing {
    pub fn new() -> Self {
        // Rejection sampling keeps every character equally likely (256 % 31 != 0).
        let mut chars = String::with_capacity(12);
        while chars.len() < 12 {
            for b in random_bytes::<16>() {
                if (b as usize) < 248 && chars.len() < 12 {
                    chars.push(ALPHABET[b as usize % ALPHABET.len()] as char);
                }
            }
        }
        Self {
            token: random_bytes(),
            code: format!("{}-{}-{}", &chars[..4], &chars[4..8], &chars[8..]),
            expires: Instant::now() + TTL,
            failures: 0,
        }
    }

    pub fn live(&self) -> bool {
        Instant::now() < self.expires && self.failures < MAX_FAILURES
    }

    pub fn code_psk(&self) -> [u8; 32] {
        code_psk(&self.code)
    }

    pub fn left(&self) -> Duration {
        self.expires.saturating_duration_since(Instant::now())
    }
}

impl Default for Pairing {
    fn default() -> Self {
        Self::new()
    }
}

/// Percent-encode a URI query value.
pub fn pct(s: &str) -> String {
    s.bytes()
        .map(|b| match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => {
                (b as char).to_string()
            }
            _ => format!("%{b:02X}"),
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn code_shape() {
        let p = Pairing::new();
        assert_eq!(p.code.len(), 14);
        assert_eq!((&p.code[4..5], &p.code[9..10]), ("-", "-"));
        assert!(
            p.code
                .chars()
                .filter(|c| *c != '-')
                .all(|c| ALPHABET.contains(&(c as u8)))
        );
        assert!(p.live());
    }

    #[test]
    fn too_many_failures_kills_it() {
        let mut p = Pairing::new();
        p.failures = MAX_FAILURES;
        assert!(!p.live());
    }

    #[test]
    fn pct_encodes() {
        assert_eq!(pct("Aiyu's PC"), "Aiyu%27s%20PC");
    }
}
