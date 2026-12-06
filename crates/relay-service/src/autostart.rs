//! Login autostart management (doc 09 §2): Linux XDG `.desktop` entry in
//! `$XDG_CONFIG_HOME/autostart/` (`relay.desktop`, dev profile: `relay-dev.desktop`).

use std::path::{Path, PathBuf};

use anyhow::{Context, Result};

#[derive(Debug, Clone)]
pub struct Autostart {
    path: PathBuf,
    dev: bool,
    exe: PathBuf,
}

impl Autostart {
    pub fn for_profile(dev: bool) -> Option<Self> {
        #[cfg(target_os = "linux")]
        {
            let dir = dirs::config_dir()?.join("autostart");
            let exe = std::env::current_exe().unwrap_or_else(|_| PathBuf::from("relay"));
            Some(Self::new(dir, dev, exe))
        }
        #[cfg(not(target_os = "linux"))]
        {
            // shortcut: Windows HKCU\...\Run entry lands with the Windows port.
            let _ = dev;
            None
        }
    }

    pub fn new(dir: PathBuf, dev: bool, exe: PathBuf) -> Self {
        let file = if dev {
            "relay-dev.desktop"
        } else {
            "relay.desktop"
        };
        Self {
            path: dir.join(file),
            dev,
            exe,
        }
    }

    pub fn path(&self) -> &Path {
        &self.path
    }

    pub fn is_enabled(&self) -> bool {
        self.path.is_file()
    }

    pub fn set_enabled(&self, on: bool) -> Result<()> {
        if on {
            if let Some(parent) = self.path.parent() {
                std::fs::create_dir_all(parent)
                    .with_context(|| format!("create {}", parent.display()))?;
            }
            std::fs::write(&self.path, self.render())
                .with_context(|| format!("write {}", self.path.display()))?;
        } else {
            match std::fs::remove_file(&self.path) {
                Ok(()) => {}
                Err(e) if e.kind() == std::io::ErrorKind::NotFound => {}
                Err(e) => {
                    return Err(e).with_context(|| format!("remove {}", self.path.display()));
                }
            }
        }
        Ok(())
    }

    fn render(&self) -> String {
        let name = if self.dev { "Relay (Dev)" } else { "Relay" };
        let exe = escape_exec_arg(&self.exe.to_string_lossy());
        let args = if self.dev {
            "--dev --hidden"
        } else {
            "--hidden"
        };
        format!(
            "[Desktop Entry]\n\
             Type=Application\n\
             Version=1.0\n\
             Name={name}\n\
             Comment=Phone and computer continuity\n\
             Exec={exe} {args}\n\
             Icon=relay\n\
             Terminal=false\n\
             X-GNOME-Autostart-enabled=true\n\
             Categories=Network;Utility;\n"
        )
    }
}

/// Quotes an argument per the Freedesktop Desktop Entry `Exec` key specification.
fn escape_exec_arg(arg: &str) -> String {
    const NEEDS_QUOTE: &[char] = &[
        ' ', '\t', '\n', '"', '\'', '\\', '>', '<', '~', '|', '&', ';', '$', '*', '?', '#', '(',
        ')', '`',
    ];
    if !arg.contains(NEEDS_QUOTE) {
        return arg.to_owned();
    }
    let mut out = String::with_capacity(arg.len() + 2);
    out.push('"');
    for ch in arg.chars() {
        if matches!(ch, '"' | '`' | '$' | '\\') {
            out.push('\\');
        }
        out.push(ch);
    }
    out.push('"');
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_dir(label: &str) -> PathBuf {
        let p =
            std::env::temp_dir().join(format!("relay-autostart-{label}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&p);
        p
    }

    #[test]
    fn release_entry_round_trips() {
        let dir = temp_dir("rel");
        let a = Autostart::new(dir.clone(), false, PathBuf::from("/usr/bin/relay"));
        assert_eq!(a.path(), dir.join("relay.desktop"));
        assert!(!a.is_enabled());

        a.set_enabled(true).unwrap();
        assert!(a.is_enabled());
        let text = std::fs::read_to_string(a.path()).unwrap();
        assert!(text.contains("Name=Relay\n"));
        assert!(text.contains("Exec=/usr/bin/relay --hidden\n"));
        assert!(text.contains("X-GNOME-Autostart-enabled=true\n"));

        a.set_enabled(false).unwrap();
        assert!(!a.is_enabled());
        // Removing again is a no-op.
        a.set_enabled(false).unwrap();
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn dev_entry_and_spaces_in_exe_path() {
        let dir = temp_dir("dev");
        let a = Autostart::new(dir.clone(), true, PathBuf::from("/opt/My Apps/relay"));
        assert_eq!(a.path(), dir.join("relay-dev.desktop"));
        a.set_enabled(true).unwrap();
        let text = std::fs::read_to_string(a.path()).unwrap();
        assert!(text.contains("Name=Relay (Dev)\n"));
        assert!(text.contains("Exec=\"/opt/My Apps/relay\" --dev --hidden\n"));
        let _ = std::fs::remove_dir_all(&dir);
    }
}
