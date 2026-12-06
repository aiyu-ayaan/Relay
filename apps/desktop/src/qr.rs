//! The pairing QR as one Slint `Path`: crisp at any scale and no bitmap.

use qrcode::{Color, EcLevel, QrCode};

/// SVG path commands (one rectangle per horizontal run of dark modules) and
/// the side length in modules. Empty path if the URI cannot be encoded.
pub fn path(uri: &str) -> (String, usize) {
    let Ok(code) = QrCode::with_error_correction_level(uri.as_bytes(), EcLevel::M) else {
        return (String::new(), 1);
    };
    let n = code.width();
    let colors = code.to_colors();
    let mut out = String::with_capacity(n * n * 4);
    for y in 0..n {
        let mut x = 0;
        while x < n {
            if colors[y * n + x] == Color::Dark {
                let start = x;
                while x < n && colors[y * n + x] == Color::Dark {
                    x += 1;
                }
                out.push_str(&format!("M{start} {y}h{}v1h-{}Z", x - start, x - start));
            } else {
                x += 1;
            }
        }
    }
    (out, n)
}

#[cfg(test)]
mod tests {
    #[test]
    fn encodes_a_pair_uri() {
        let (p, n) = super::path("relay://pair?v=1&id=abc&n=PC&k=key&t=tok&a=192.168.1.2&p=9437");
        assert!(n >= 21 && p.starts_with('M') && p.ends_with('Z'));
    }
}
