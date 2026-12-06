//! Login autostart management (doc 09 §2): Linux XDG `.desktop` entry in
//! `$XDG_CONFIG_HOME/autostart/` (`relay.desktop`, dev profile: `relay-dev.desktop`)
//! and Windows `HKCU\Software\Microsoft\Windows\CurrentVersion\Run` entry.

use std::path::{Path, PathBuf};

#[cfg(target_os = "linux")]
use anyhow::Context;
use anyhow::Result;

/// Windows `Run` registry value name for the active profile.
pub fn windows_value_name(dev: bool) -> &'static str {
    if dev { "Relay (Dev)" } else { "Relay" }
}

/// Builds the Windows `Run` registry command line, stripping any `\\?\`
/// extended-length verbatim prefix, quoting the executable path, and
/// appending `--hidden` (or `--dev --hidden` for dev builds).
pub fn windows_run_command(exe: &Path, dev: bool) -> String {
    let raw = exe.to_string_lossy();
    let clean = if let Some(unc) = raw.strip_prefix(r"\\?\UNC\") {
        format!(r"\\{unc}")
    } else if let Some(rest) = raw.strip_prefix(r"\\?\") {
        rest.to_owned()
    } else {
        raw.into_owned()
    };
    let args = if dev { "--dev --hidden" } else { "--hidden" };
    format!("\"{clean}\" {args}")
}

#[cfg(any(windows, test))]
fn to_wide_null(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(std::iter::once(0)).collect()
}

#[derive(Debug, Clone)]
pub struct Autostart {
    #[cfg(target_os = "linux")]
    path: PathBuf,
    #[cfg(any(target_os = "linux", windows))]
    dev: bool,
    #[cfg(any(target_os = "linux", windows))]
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
        #[cfg(windows)]
        {
            let exe = std::env::current_exe().ok()?;
            Some(Self { dev, exe })
        }
        #[cfg(not(any(target_os = "linux", windows)))]
        {
            let _ = dev;
            None
        }
    }

    #[cfg(target_os = "linux")]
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

    #[cfg(target_os = "linux")]
    pub fn path(&self) -> &Path {
        &self.path
    }

    pub fn is_enabled(&self) -> bool {
        #[cfg(target_os = "linux")]
        {
            self.path.is_file()
        }
        #[cfg(windows)]
        {
            win::is_enabled(self.dev)
        }
        #[cfg(not(any(target_os = "linux", windows)))]
        {
            false
        }
    }

    pub fn set_enabled(&self, on: bool) -> Result<()> {
        #[cfg(target_os = "linux")]
        {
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
        #[cfg(windows)]
        {
            win::set_enabled(&self.exe, self.dev, on)
        }
        #[cfg(not(any(target_os = "linux", windows)))]
        {
            let _ = on;
            Ok(())
        }
    }

    #[cfg(target_os = "linux")]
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
#[cfg(target_os = "linux")]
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

#[cfg(windows)]
mod win {
    use std::path::Path;

    use anyhow::{Context, Result, bail};
    use windows_sys::Win32::Foundation::{ERROR_FILE_NOT_FOUND, ERROR_SUCCESS};
    use windows_sys::Win32::System::Registry::{
        HKEY, HKEY_CURRENT_USER, KEY_READ, KEY_SET_VALUE, REG_OPTION_NON_VOLATILE, REG_SZ,
        RegCloseKey, RegCreateKeyExW, RegDeleteValueW, RegOpenKeyExW, RegQueryValueExW,
        RegSetValueExW,
    };

    use super::{to_wide_null, windows_run_command, windows_value_name};

    const RUN_KEY: &str = r"Software\Microsoft\Windows\CurrentVersion\Run";

    struct RegKey(HKEY);

    impl Drop for RegKey {
        fn drop(&mut self) {
            // SAFETY: `self.0` is an open HKEY acquired from `RegOpenKeyExW` or `RegCreateKeyExW`.
            unsafe {
                RegCloseKey(self.0);
            }
        }
    }

    pub fn is_enabled(dev: bool) -> bool {
        let subkey = to_wide_null(RUN_KEY);
        let mut hkey: HKEY = std::ptr::null_mut();
        // SAFETY: `subkey` is null-terminated UTF-16; `hkey` receives the opened handle.
        let status =
            unsafe { RegOpenKeyExW(HKEY_CURRENT_USER, subkey.as_ptr(), 0, KEY_READ, &mut hkey) };
        if status != ERROR_SUCCESS {
            return false;
        }
        let key = RegKey(hkey);
        let name = to_wide_null(windows_value_name(dev));
        let mut value_type: u32 = 0;
        // SAFETY: Querying existence and type only (`lpData` and `lpcbData` are NULL).
        let status = unsafe {
            RegQueryValueExW(
                key.0,
                name.as_ptr(),
                std::ptr::null(),
                &mut value_type,
                std::ptr::null_mut(),
                std::ptr::null_mut(),
            )
        };
        status == ERROR_SUCCESS && value_type == REG_SZ
    }

    pub fn set_enabled(exe: &Path, dev: bool, on: bool) -> Result<()> {
        let subkey = to_wide_null(RUN_KEY);
        let name = to_wide_null(windows_value_name(dev));
        if on {
            let mut hkey: HKEY = std::ptr::null_mut();
            // SAFETY: `subkey` is null-terminated UTF-16; optional class/security/disposition are NULL.
            let status = unsafe {
                RegCreateKeyExW(
                    HKEY_CURRENT_USER,
                    subkey.as_ptr(),
                    0,
                    std::ptr::null(),
                    REG_OPTION_NON_VOLATILE,
                    KEY_SET_VALUE,
                    std::ptr::null(),
                    &mut hkey,
                    std::ptr::null_mut(),
                )
            };
            if status != ERROR_SUCCESS {
                bail!("RegCreateKeyExW failed with Win32 error {status}");
            }
            let key = RegKey(hkey);
            let cmd = to_wide_null(&windows_run_command(exe, dev));
            let byte_len = u32::try_from(cmd.len() * std::mem::size_of::<u16>())
                .context("command too long")?;
            // SAFETY: `name` and `cmd` are null-terminated UTF-16; `byte_len` is the exact byte count including NUL.
            let status = unsafe {
                RegSetValueExW(
                    key.0,
                    name.as_ptr(),
                    0,
                    REG_SZ,
                    cmd.as_ptr().cast::<u8>(),
                    byte_len,
                )
            };
            if status != ERROR_SUCCESS {
                bail!("RegSetValueExW failed with Win32 error {status}");
            }
            Ok(())
        } else {
            let mut hkey: HKEY = std::ptr::null_mut();
            // SAFETY: `subkey` is null-terminated UTF-16; `hkey` receives the opened handle.
            let status = unsafe {
                RegOpenKeyExW(
                    HKEY_CURRENT_USER,
                    subkey.as_ptr(),
                    0,
                    KEY_SET_VALUE,
                    &mut hkey,
                )
            };
            if status == ERROR_FILE_NOT_FOUND {
                return Ok(());
            }
            if status != ERROR_SUCCESS {
                bail!("RegOpenKeyExW failed with Win32 error {status}");
            }
            let key = RegKey(hkey);
            // SAFETY: `key.0` is open with `KEY_SET_VALUE` and `name` is null-terminated UTF-16.
            let status = unsafe { RegDeleteValueW(key.0, name.as_ptr()) };
            if status == ERROR_SUCCESS || status == ERROR_FILE_NOT_FOUND {
                Ok(())
            } else {
                bail!("RegDeleteValueW failed with Win32 error {status}");
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[cfg(target_os = "linux")]
    fn temp_dir(label: &str) -> PathBuf {
        let p =
            std::env::temp_dir().join(format!("relay-autostart-{label}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&p);
        p
    }

    #[cfg(target_os = "linux")]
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

    #[cfg(target_os = "linux")]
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

    #[test]
    fn windows_value_names_match_profile() {
        assert_eq!(windows_value_name(false), "Relay");
        assert_eq!(windows_value_name(true), "Relay (Dev)");
    }

    #[test]
    fn windows_run_command_quotes_and_strips_verbatim_prefix() {
        assert_eq!(
            windows_run_command(Path::new(r"C:\Program Files\Relay\relay.exe"), false),
            r#""C:\Program Files\Relay\relay.exe" --hidden"#
        );
        assert_eq!(
            windows_run_command(
                Path::new(r"\\?\C:\Users\aiyu\AppData\Local\Relay\relay.exe"),
                true
            ),
            r#""C:\Users\aiyu\AppData\Local\Relay\relay.exe" --dev --hidden"#
        );
        assert_eq!(
            windows_run_command(Path::new(r"\\?\UNC\nas\share\relay.exe"), false),
            r#""\\nas\share\relay.exe" --hidden"#
        );
    }

    #[test]
    fn wide_strings_are_null_terminated() {
        let w = to_wide_null("Relay");
        assert_eq!(
            w,
            vec![
                b'R' as u16,
                b'e' as u16,
                b'l' as u16,
                b'a' as u16,
                b'y' as u16,
                0
            ]
        );
        assert_eq!(w.len() * 2, 12);
    }
}
