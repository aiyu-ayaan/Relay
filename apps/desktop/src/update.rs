//! In-app update from GitHub Releases (doc 09 §8), the desktop twin of the Android updater.
//!
//! Linux (the tarball install, scripts/install-linux.sh) swaps its own binary in place and restarts;
//! Windows runs the release's installer silently, which closes Relay and starts the new one.
//! Only release builds update: a dev build is told apart by `--dev` / `RELAY_PROFILE=dev` or a debug build.

use std::io::Read;
use std::path::{Path, PathBuf};

use serde_json::Value;
use sha2::{Digest, Sha256};

const RELEASES: &str = "https://api.github.com/repos/aiyu-ayaan/Relay/releases?per_page=30";
pub const RELEASES_PAGE: &str = "https://github.com/aiyu-ayaan/Relay/releases";

/// The release asset this platform installs; release.yml names them. None: no build for this OS.
#[cfg(target_os = "linux")]
pub const ASSET_SUFFIX: Option<&str> = Some("-linux-x86_64.tar.gz");
#[cfg(windows)]
pub const ASSET_SUFFIX: Option<&str> = Some("-Setup.exe");
#[cfg(not(any(target_os = "linux", windows)))]
pub const ASSET_SUFFIX: Option<&str> = None;

pub const INSTALLED: &str = env!("CARGO_PKG_VERSION");

#[derive(Clone, Debug, PartialEq)]
pub struct Update {
    pub version: String,
    pub url: String,
    /// The release description in Markdown; empty when it has none.
    pub notes: String,
    /// Hex SHA-256 GitHub reports for the asset, checked after the download.
    pub sha256: Option<String>,
}

pub struct Check {
    pub update: Option<Update>,
    pub installed_notes: Option<String>,
}

#[derive(Debug)]
pub enum Error {
    /// The folder Relay runs from can't be written (a system-wide install): update from the releases page.
    /// The Windows installer installs per user, so only the Linux swap meets it.
    #[cfg_attr(windows, allow(dead_code))]
    NotWritable,
    Other(String),
}

impl<E: std::fmt::Display> From<E> for Error {
    fn from(e: E) -> Self {
        Error::Other(e.to_string())
    }
}

/// `1.2.3-beta.4` as [major, minor, patch, stage, number]; stage alpha 0, beta 1, stable 2.
/// None for any other shape.
pub fn version_key(text: &str) -> Option<[u64; 5]> {
    let text = text.trim().trim_start_matches('v');
    let (core, pre) = match text.split_once('-') {
        Some((c, p)) => (c, Some(p)),
        None => (text, None),
    };
    let mut parts = core.split('.').map(|n| n.parse::<u64>().ok());
    let (major, minor, patch) = (parts.next()??, parts.next()??, parts.next()??);
    if parts.next().is_some() {
        return None;
    }
    // A stable release has no pre-release number and still sorts above every one of its pre-releases.
    let (stage, number) = match pre {
        None => (2, u64::MAX),
        Some(p) => {
            let (label, n) = p.split_once('.')?;
            let stage = match label {
                "alpha" => 0,
                "beta" => 1,
                _ => return None,
            };
            (stage, n.parse().ok()?)
        }
    };
    Some([major, minor, patch, stage, number])
}

/// Stage of a channel name: "alpha" 0, "beta" 1, anything else stable 2.
pub fn stage_of(channel: &str) -> u64 {
    match channel {
        "alpha" => 0,
        "beta" => 1,
        _ => 2,
    }
}

/// The channel a build belongs to, the default: whoever installed an alpha wants alphas.
pub fn channel_of(version: &str) -> &'static str {
    match version_key(version).map(|k| k[3]) {
        Some(0) => "alpha",
        Some(1) => "beta",
        _ => "stable",
    }
}

/// The newest release on `channel` newer than `installed` that carries `suffix`'s asset.
pub fn pick(releases: &Value, installed: &str, channel: &str, suffix: &str) -> Option<Update> {
    let current = version_key(installed)?;
    let stage = stage_of(channel);
    let mut best: Option<([u64; 5], Update)> = None;
    for release in releases.as_array()? {
        let Some(tag) = release["tag_name"].as_str() else {
            continue;
        };
        let Some(key) = version_key(tag) else {
            continue;
        };
        if key[3] < stage || key <= current || best.as_ref().is_some_and(|(b, _)| key <= *b) {
            continue;
        }
        let Some(url) = release["assets"].as_array().and_then(|a| {
            a.iter().find(|a| {
                a["browser_download_url"]
                    .as_str()
                    .is_some_and(|u| u.ends_with(suffix))
            })
        }) else {
            continue;
        };
        best = Some((
            key,
            Update {
                version: tag.trim_start_matches('v').to_owned(),
                url: url["browser_download_url"].as_str()?.to_owned(),
                notes: release["body"].as_str().unwrap_or_default().to_owned(),
                sha256: url["digest"]
                    .as_str()
                    .and_then(|d| d.strip_prefix("sha256:"))
                    .map(str::to_owned),
            },
        ));
    }
    best.map(|(_, u)| u)
}

/// The notes of the release of `version`, None when it was never released or has none.
pub fn notes_of(releases: &Value, version: &str) -> Option<String> {
    let tag = format!("v{}", version.trim());
    releases
        .as_array()?
        .iter()
        .find(|r| r["tag_name"].as_str() == Some(tag.as_str()))
        .and_then(|r| r["body"].as_str())
        .filter(|b| !b.trim().is_empty())
        .map(str::to_owned)
}

/// Release notes for a plain text label: Markdown headings and list marks simplified.
// shortcut: Slint has no Markdown text; the notes are CHANGELOG bullet lists, which read fine this way.
pub fn plain_notes(markdown: &str) -> String {
    markdown
        .lines()
        .map(|l| {
            let l = l.trim_end().trim_start_matches('#').trim_start();
            match l.strip_prefix("- ").or_else(|| l.strip_prefix("* ")) {
                Some(rest) => format!("• {rest}"),
                None => l.to_owned(),
            }
        })
        .collect::<Vec<_>>()
        .join("\n")
        .trim()
        .to_owned()
}

fn agent() -> ureq::Agent {
    ureq::AgentBuilder::new()
        .timeout_connect(std::time::Duration::from_secs(10))
        .timeout_read(std::time::Duration::from_secs(30))
        .user_agent("Relay") // GitHub rejects requests without one
        .build()
}

/// Asks GitHub (public API, no key) for a newer release on `channel`.
pub fn check(channel: &str) -> Result<Check, Error> {
    let body = agent()
        .get(RELEASES)
        .set("Accept", "application/vnd.github+json")
        .call()?
        .into_string()?;
    let releases: Value = serde_json::from_str(&body)?;
    Ok(Check {
        update: ASSET_SUFFIX.and_then(|s| pick(&releases, INSTALLED, channel, s)),
        installed_notes: notes_of(&releases, INSTALLED),
    })
}

/// Downloads `update` into `dir` (replacing an earlier download), checking GitHub's SHA-256 when it gave one.
/// `progress` hears whole percents.
pub fn download(
    update: &Update,
    dir: &Path,
    mut progress: impl FnMut(u8),
) -> Result<PathBuf, Error> {
    let _ = std::fs::remove_dir_all(dir);
    std::fs::create_dir_all(dir)?;
    let name = update.url.rsplit('/').next().unwrap_or("relay-update");
    let file = dir.join(name);
    let response = agent().get(&update.url).call()?;
    let total: u64 = response
        .header("Content-Length")
        .and_then(|l| l.parse().ok())
        .unwrap_or(0);
    let mut input = response.into_reader();
    let mut out = std::fs::File::create(&file)?;
    let mut hash = Sha256::new();
    let mut buffer = vec![0u8; 64 * 1024];
    let (mut done, mut shown) = (0u64, 0u8);
    loop {
        let read = input.read(&mut buffer)?;
        if read == 0 {
            break;
        }
        std::io::Write::write_all(&mut out, &buffer[..read])?;
        hash.update(&buffer[..read]);
        done += read as u64;
        if let Some(percent) = (done * 100).checked_div(total) {
            let percent = percent.min(100) as u8;
            if percent != shown {
                shown = percent;
                progress(percent);
            }
        }
    }
    let got: String = hash.finalize().iter().map(|b| format!("{b:02x}")).collect();
    if let Some(want) = update
        .sha256
        .as_ref()
        .filter(|w| !w.eq_ignore_ascii_case(&got))
    {
        let _ = std::fs::remove_file(&file);
        return Err(Error::Other(format!(
            "checksum mismatch for {name}: want {want}"
        )));
    }
    Ok(file)
}

/// The running binary's path, read at start: once it is renamed over, `/proc/self/exe` names the old,
/// deleted file (`relay (deleted)`), so neither the swap nor the restart may ask again.
static EXE: OnceLock<PathBuf> = OnceLock::new();

fn exe() -> Result<PathBuf, Error> {
    let path = EXE.get_or_init(|| std::env::current_exe().unwrap_or_default());
    if path.as_os_str().is_empty() {
        return Err(Error::Other("no path for the running binary".into()));
    }
    Ok(path.clone())
}

/// Puts the new `relay` from the release tarball in place of the running binary.
/// The caller restarts afterwards ([`restart`]).
#[cfg(target_os = "linux")]
pub fn apply(download: &Path) -> Result<(), Error> {
    use std::os::unix::fs::PermissionsExt;
    let exe = exe()?;
    let dir = exe.parent().ok_or(Error::NotWritable)?;
    // Staged beside the binary so the final rename stays on one filesystem and is atomic.
    let stage = dir.join(".relay-update");
    let _ = std::fs::remove_dir_all(&stage);
    std::fs::create_dir(&stage).map_err(|_| Error::NotWritable)?;
    let result = (|| {
        // The tarball's layout is relay/relay (release.yml); only that file is taken.
        let status = std::process::Command::new("tar")
            .arg("-xzf")
            .arg(download)
            .arg("-C")
            .arg(&stage)
            .arg("relay/relay")
            .status()?;
        if !status.success() {
            return Err(Error::Other(format!("tar exited with {status}")));
        }
        let new = stage.join("relay/relay");
        std::fs::set_permissions(&new, std::fs::Permissions::from_mode(0o755))?;
        std::fs::rename(&new, &exe).map_err(|_| Error::NotWritable)
    })();
    let _ = std::fs::remove_dir_all(&stage);
    if result.is_ok() {
        let _ = std::fs::remove_file(download);
    }
    result
}

/// Starts the release's installer, which closes Relay and starts the new one (relay.iss, `/relaunch=1`).
#[cfg(windows)]
pub fn apply(download: &Path) -> Result<(), Error> {
    std::process::Command::new(download)
        .args(["/SILENT", "/SUPPRESSMSGBOXES", "/NORESTART", "/relaunch=1"])
        .spawn()?;
    Ok(())
}

#[cfg(not(any(target_os = "linux", windows)))]
pub fn apply(_download: &Path) -> Result<(), Error> {
    Err(Error::NotWritable)
}

/// Replaces this process with the swapped binary, once the single-instance lock is released.
#[cfg(target_os = "linux")]
pub fn restart() {
    use std::os::unix::process::CommandExt;
    if let Ok(exe) = exe() {
        let e = std::process::Command::new(exe).exec();
        tracing::warn!("restart after update: {e}");
    }
}

/// The installer starts the new Relay itself.
#[cfg(not(target_os = "linux"))]
pub fn restart() {}

// --- UI glue: everything below runs on the Slint thread or hands work to a plain thread. ---------------

use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{RecvTimeoutError, Sender};
use std::sync::{Mutex, OnceLock};
use std::time::Duration;

use relay_service::{CommandSender, UiCommand};
use slint::{ComponentHandle, SharedString};

use crate::AppWindow;

/// Wakes the checker early: Check again, or a new channel.
static WAKE: OnceLock<Sender<()>> = OnceLock::new();
/// The channel the user picked; empty follows the installed build ([`channel_of`]).
static CHANNEL: Mutex<String> = Mutex::new(String::new());
/// The update the last check found, for the Update button.
static FOUND: Mutex<Option<Update>> = Mutex::new(None);
/// Set once the new binary is in place: `main` restarts on it after the event loop ends.
pub static RESTART: AtomicBool = AtomicBool::new(false);

const CHANNELS: [&str; 3] = ["stable", "beta", "alpha"];
const EVERY: Duration = Duration::from_secs(12 * 60 * 60);

fn channel() -> String {
    let c = CHANNEL.lock().unwrap().clone();
    if c.is_empty() {
        channel_of(INSTALLED).to_owned()
    } else {
        c
    }
}

fn channel_index(c: &str) -> i32 {
    CHANNELS.iter().position(|n| *n == c).unwrap_or(0) as i32
}

fn wake() {
    if let Some(tx) = WAKE.get() {
        let _ = tx.send(());
    }
}

/// The stored channel from the service's Settings event.
pub fn on_settings(w: &AppWindow, stored: &str) {
    let changed = {
        let mut c = CHANNEL.lock().unwrap();
        let changed = *c != stored;
        *c = stored.to_owned();
        changed
    };
    w.set_update_channel(channel_index(&channel()));
    if changed && !stored.is_empty() {
        wake();
    }
}

/// Settings > Updates callbacks, and a check shortly after start and every 12 hours (a sleeping thread).
/// A dev build never checks.
pub fn wire(window: &AppWindow, cmd: CommandSender, dev: bool, data_dir: std::path::PathBuf) {
    let _ = exe();
    window.set_update_installed(INSTALLED.into());
    window.set_update_channel(channel_index(&channel()));
    if dev || cfg!(debug_assertions) {
        window.set_update_state("dev".into());
        return;
    }

    window.on_check_update(wake);
    window.on_open_releases(|| crate::open_path(RELEASES_PAGE.into()));
    let w = window.as_weak();
    window.on_set_update_channel(move |i| {
        let name = CHANNELS[i.clamp(0, 2) as usize];
        *CHANNEL.lock().unwrap() = name.to_owned();
        if let Some(w) = w.upgrade() {
            w.set_update_channel(i);
        }
        let _ = cmd.send(UiCommand::SetUpdateChannel(name.into()));
        wake();
    });
    let w = window.as_weak();
    window.on_install_update(move || {
        let Some(update) = FOUND.lock().unwrap().clone() else {
            return;
        };
        if let Some(w) = w.upgrade() {
            w.set_update_state("downloading".into());
            w.set_update_progress(0);
        }
        let (w, dir) = (w.clone(), data_dir.join("updates"));
        std::thread::spawn(move || {
            let progress = |p: u8| {
                let w = w.clone();
                let _ = slint::invoke_from_event_loop(move || {
                    if let Some(w) = w.upgrade() {
                        w.set_update_progress(p as i32);
                    }
                });
            };
            let result = download(&update, &dir, progress).and_then(|file| apply(&file));
            let _ = slint::invoke_from_event_loop(move || {
                let Some(w) = w.upgrade() else { return };
                match result {
                    Ok(()) => {
                        w.set_update_state("restarting".into());
                        RESTART.store(true, Ordering::SeqCst);
                        // A moment for "Restarting…" to show before the window goes.
                        slint::Timer::single_shot(Duration::from_millis(800), || {
                            let _ = slint::quit_event_loop();
                        });
                    }
                    Err(Error::NotWritable) => w.set_update_state("not_writable".into()),
                    Err(Error::Other(e)) => {
                        tracing::warn!("update {}: {e}", update.version);
                        w.set_update_state("install_failed".into());
                    }
                }
            });
        });
    });

    let (tx, rx) = std::sync::mpsc::channel();
    let _ = WAKE.set(tx);
    let w = window.as_weak();
    std::thread::spawn(move || {
        let mut notified = String::new();
        // A few seconds for the service and the network after login before the first request.
        let mut wait = Duration::from_secs(5);
        loop {
            if let Err(RecvTimeoutError::Disconnected) = rx.recv_timeout(wait) {
                return;
            }
            wait = EVERY;
            let ui = w.clone();
            let _ = slint::invoke_from_event_loop(move || {
                if let Some(w) = ui.upgrade().filter(|w| !busy(w)) {
                    w.set_update_state("checking".into());
                }
            });
            let result = check(&channel());
            let notify = match &result {
                Ok(Check {
                    update: Some(u), ..
                }) if u.version != notified => {
                    notified = u.version.clone();
                    true
                }
                _ => false,
            };
            let ui = w.clone();
            let _ = slint::invoke_from_event_loop(move || {
                if let Some(w) = ui.upgrade() {
                    show(&w, result, notify);
                }
            });
        }
    });
}

/// A download or restart in progress keeps its state; a check doesn't replace it.
fn busy(w: &AppWindow) -> bool {
    matches!(w.get_update_state().as_str(), "downloading" | "restarting")
}

fn show(w: &AppWindow, result: Result<Check, Error>, notify: bool) {
    if busy(w) {
        return;
    }
    match result {
        Ok(check) => {
            *FOUND.lock().unwrap() = check.update.clone();
            match check.update {
                Some(u) => {
                    let version: SharedString = u.version.into();
                    w.set_update_state("available".into());
                    w.set_update_version(version.clone());
                    w.set_update_notes(plain_notes(&u.notes).into());
                    if notify {
                        crate::notify::send(
                            w.get_app_name().to_string(),
                            w.invoke_notify_title("update".into(), version.clone(), 0)
                                .to_string(),
                            w.invoke_notify_body("update".into(), version, 0)
                                .to_string(),
                            false,
                        );
                    }
                }
                None => {
                    let state = if ASSET_SUFFIX.is_some() {
                        "none"
                    } else {
                        "unsupported"
                    };
                    w.set_update_state(state.into());
                    w.set_update_notes(
                        check
                            .installed_notes
                            .map(|n| plain_notes(&n))
                            .unwrap_or_default()
                            .into(),
                    );
                }
            }
        }
        Err(e) => {
            tracing::info!("update check: {e:?}");
            w.set_update_state("failed".into());
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn release(tag: &str, assets: &[&str]) -> Value {
        let v = tag.trim_start_matches('v');
        serde_json::json!({
            "tag_name": tag,
            "body": format!("## {tag}\n- notes {tag}"),
            "assets": assets.iter().map(|s| serde_json::json!({
                "browser_download_url": format!("https://x/Relay-{v}{s}"),
                "digest": "sha256:ab12",
            })).collect::<Vec<_>>(),
        })
    }

    const LINUX: &str = "-linux-x86_64.tar.gz";
    const WINDOWS: &str = "-Setup.exe";

    fn releases() -> Value {
        Value::Array(vec![
            release("v0.2.0-alpha.1", &[LINUX, WINDOWS, ".apk"]),
            release("v0.1.1", &[".apk"]),
            release("v0.1.0", &[LINUX, WINDOWS]),
            release("v0.1.0-beta.2", &[WINDOWS]),
            release("v0.1.0-alpha.3", &[LINUX]),
        ])
    }

    #[test]
    fn orders_stages_and_numbers() {
        assert_eq!(version_key("0.1.0-alpha.3"), Some([0, 1, 0, 0, 3]));
        assert_eq!(version_key("v0.1.0"), Some([0, 1, 0, 2, u64::MAX]));
        assert!(version_key("0.1.0-beta.2") < version_key("0.1.0"));
        assert_eq!(version_key("0.1.0-dev"), None);
        assert_eq!(version_key("0.1"), None);
    }

    #[test]
    fn channel_of_installed_build() {
        assert_eq!(channel_of("0.1.0-alpha.3"), "alpha");
        assert_eq!(channel_of("0.1.0-beta.1"), "beta");
        assert_eq!(channel_of("0.1.0"), "stable");
    }

    #[test]
    fn picks_this_platforms_asset() {
        let r = releases();
        let linux = pick(&r, "0.1.0-alpha.1", "alpha", LINUX).unwrap();
        assert_eq!(linux.version, "0.2.0-alpha.1");
        assert_eq!(
            linux.url,
            "https://x/Relay-0.2.0-alpha.1-linux-x86_64.tar.gz"
        );
        assert_eq!(linux.sha256.as_deref(), Some("ab12"));
        let windows = pick(&r, "0.1.0-alpha.1", "alpha", WINDOWS).unwrap();
        assert_eq!(windows.url, "https://x/Relay-0.2.0-alpha.1-Setup.exe");
    }

    #[test]
    fn stable_skips_pre_releases_and_releases_without_the_asset() {
        let r = releases();
        assert_eq!(
            pick(&r, "0.1.0-beta.1", "stable", LINUX).unwrap().version,
            "0.1.0"
        );
        assert_eq!(pick(&r, "0.1.0", "stable", LINUX), None);
        // beta.2 carries only the Windows installer.
        assert_eq!(
            pick(&r, "0.1.0-beta.1", "beta", WINDOWS).unwrap().version,
            "0.1.0"
        );
        assert_eq!(
            pick(&r, "0.1.0-alpha.1", "beta", LINUX).unwrap().version,
            "0.1.0"
        );
    }

    #[test]
    fn notes_of_installed_and_plain_text() {
        let r = releases();
        assert_eq!(
            notes_of(&r, "0.1.0").as_deref(),
            Some("## v0.1.0\n- notes v0.1.0")
        );
        assert_eq!(notes_of(&r, "9.9.9"), None);
        assert_eq!(plain_notes("## v0.1.0\n\n- a\n* b\n"), "v0.1.0\n\n• a\n• b");
    }
}
