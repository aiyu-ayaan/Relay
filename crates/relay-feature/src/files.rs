//! Writing what a peer sends (hard rule 3): names are cleaned, files land only in
//! the received-files folder, and nothing is overwritten.

use std::path::{Path, PathBuf};

/// A file name from a peer, made safe: last path part only, plain characters,
/// no leading dots, not a Windows device name, bounded. `None` when nothing usable is left.
pub fn safe_name(name: &str) -> Option<String> {
    let base = name.rsplit(['/', '\\']).next().unwrap_or_default();
    let s: String = base
        .chars()
        .filter(|c| c.is_alphanumeric() || " -_.()".contains(*c))
        .take(120)
        .collect();
    let s = s
        .trim_start_matches(['.', ' '])
        .trim_end_matches([' ', '.']);
    let stem = s.split('.').next().unwrap_or_default().to_ascii_uppercase();
    let reserved = matches!(stem.as_str(), "CON" | "PRN" | "AUX" | "NUL")
        || ((stem.starts_with("COM") || stem.starts_with("LPT")) && stem.len() == 4);
    (!s.is_empty() && !reserved).then(|| s.to_string())
}

/// `dir/name`, or `dir/stem (2).ext` and so on when taken.
pub fn unique(dir: &Path, name: &str) -> PathBuf {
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn names() {
        assert_eq!(safe_name("../../etc/passwd").as_deref(), Some("passwd"));
        assert_eq!(safe_name("C:\\x\\IMG_1.jpg").as_deref(), Some("IMG_1.jpg"));
        assert_eq!(safe_name(".."), None);
        assert_eq!(safe_name(".hidden.jpg").as_deref(), Some("hidden.jpg"));
        assert_eq!(safe_name("CON.jpg"), None);
        assert_eq!(safe_name("a<b>:c|?\u{7}.png").as_deref(), Some("abc.png"));
    }
}
