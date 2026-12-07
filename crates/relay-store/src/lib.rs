//! SQLite: the desktop's identity, settings and the phones it trusts.
//! Adapted from Switchboard `backend/src/store.rs`.

use std::path::Path;
use std::sync::Mutex;
use std::time::{SystemTime, UNIX_EPOCH};

use anyhow::Result;
use relay_core::b64;
use relay_core::crypto::{KeyPair, random_bytes};
use rusqlite::{Connection, OptionalExtension, params};

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Device {
    pub id: String,
    pub name: String,
    pub static_pk: [u8; 32],
    pub paired_at: i64,
    pub last_seen: i64,
}

/// Where the host's secret key lives. The OS keychain in the real app; tests
/// pass a fake or none at all.
pub trait Vault: Send + Sync {
    fn get(&self, host_id: &str) -> Result<Option<Vec<u8>>>;
    fn set(&self, host_id: &str, secret: &[u8]) -> Result<()>;
}

/// Secret Service (Linux) or Credential Manager (Windows). One entry per host
/// id, so a dev profile and the installed app never share a key.
#[cfg(any(target_os = "linux", windows))]
struct Keychain;

#[cfg(any(target_os = "linux", windows))]
impl Keychain {
    /// The Linux backend runs its own async runtime; keep it off ours. A session
    /// bus with no Secret Service on it can stall, so give up after a few seconds.
    fn off_runtime<T: Send + 'static>(f: impl FnOnce() -> Result<T> + Send + 'static) -> Result<T> {
        let (tx, rx) = std::sync::mpsc::channel();
        std::thread::spawn(move || {
            let _ = tx.send(f());
        });
        rx.recv_timeout(std::time::Duration::from_secs(4))
            .unwrap_or_else(|_| anyhow::bail!("the keychain did not answer"))
    }
}

#[cfg(any(target_os = "linux", windows))]
impl Vault for Keychain {
    fn get(&self, host_id: &str) -> Result<Option<Vec<u8>>> {
        let host_id = host_id.to_owned();
        Self::off_runtime(move || {
            match keyring::Entry::new("relay", &format!("host-key:{host_id}"))?.get_secret() {
                Ok(v) => Ok(Some(v)),
                Err(keyring::Error::NoEntry) => Ok(None),
                Err(e) => Err(e.into()),
            }
        })
    }

    fn set(&self, host_id: &str, secret: &[u8]) -> Result<()> {
        let (host_id, secret) = (host_id.to_owned(), secret.to_vec());
        Self::off_runtime(move || {
            Ok(
                keyring::Entry::new("relay", &format!("host-key:{host_id}"))?
                    .set_secret(&secret)?,
            )
        })
    }
}

pub fn now() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0)
}

#[cfg(unix)]
fn owner_only(path: &Path) {
    use std::os::unix::fs::PermissionsExt;
    let _ = std::fs::set_permissions(path, std::fs::Permissions::from_mode(0o600));
}

// shortcut: Windows files inherit the user profile's ACL, which is already per user.
#[cfg(not(unix))]
fn owner_only(_: &Path) {}

pub struct Store {
    db: Mutex<Connection>,
    vault: Option<Box<dyn Vault>>,
}

/// One entry per schema version; append, never edit.
const MIGRATIONS: &[&str] = &[
    "CREATE TABLE meta (key TEXT PRIMARY KEY, value BLOB NOT NULL);
     CREATE TABLE devices (
         id TEXT PRIMARY KEY,
         name TEXT NOT NULL,
         static_pk BLOB NOT NULL,
         paired_at INTEGER NOT NULL,
         last_seen INTEGER NOT NULL
     );",
    "CREATE TABLE commands (
         id INTEGER PRIMARY KEY,
         name TEXT NOT NULL,
         command TEXT NOT NULL,
         position INTEGER NOT NULL
     );",
];

impl Store {
    /// `use_keychain: false` keeps the host key in the 0600 database (headless boxes, `RELAY_NO_KEYCHAIN=1`).
    pub fn open(path: &Path, use_keychain: bool) -> Result<Self> {
        if let Some(dir) = path.parent()
            && !dir.as_os_str().is_empty()
        {
            std::fs::create_dir_all(dir)?;
        }
        #[cfg(any(target_os = "linux", windows))]
        let vault: Option<Box<dyn Vault>> =
            use_keychain.then(|| Box::new(Keychain) as Box<dyn Vault>);
        #[cfg(not(any(target_os = "linux", windows)))]
        let vault: Option<Box<dyn Vault>> = {
            let _ = use_keychain;
            None
        };
        let store = Self::init(Connection::open(path)?, vault)?;
        // The database can hold the host secret on a machine with no keychain: this user only.
        for suffix in ["", "-wal", "-shm"] {
            let mut p = path.as_os_str().to_owned();
            p.push(suffix);
            owner_only(Path::new(&p));
        }
        Ok(store)
    }

    pub fn memory() -> Result<Self> {
        Self::init(Connection::open_in_memory()?, None)
    }

    fn init(db: Connection, vault: Option<Box<dyn Vault>>) -> Result<Self> {
        db.execute_batch("PRAGMA journal_mode = WAL;")?;
        let version: usize = db.query_row("PRAGMA user_version", [], |r| r.get(0))?;
        for (i, m) in MIGRATIONS.iter().enumerate().skip(version) {
            db.execute_batch(&format!(
                "BEGIN; {m} PRAGMA user_version = {}; COMMIT;",
                i + 1
            ))?;
        }
        Ok(Self {
            db: Mutex::new(db),
            vault,
        })
    }

    fn meta(&self, key: &str) -> Result<Option<Vec<u8>>> {
        Ok(self
            .db
            .lock()
            .unwrap()
            .query_row("SELECT value FROM meta WHERE key = ?1", [key], |r| r.get(0))
            .optional()?)
    }

    fn set_meta(&self, key: &str, value: &[u8]) -> Result<()> {
        self.db.lock().unwrap().execute(
            "INSERT OR REPLACE INTO meta (key, value) VALUES (?1, ?2)",
            params![key, value],
        )?;
        Ok(())
    }

    /// Host id and static key pair, created on first run. The secret goes to
    /// the OS keychain; with none (or a refused write) it stays in the database.
    /// A keychain that exists but cannot be read is an error, never a new
    /// identity: that would orphan every paired phone (Switchboard rule).
    pub fn identity(&self) -> Result<(String, KeyPair)> {
        if let Some(id) = self.meta("host_id")? {
            let id = String::from_utf8(id)?;
            let sk = match (&self.vault, self.meta("host_sk")?) {
                (_, Some(sk)) => Some(sk),
                (Some(v), None) => v
                    .get(&id)
                    .map_err(|e| e.context("cannot read the host key from the OS keychain"))?,
                (None, None) => None,
            };
            if let Some(sk) = sk {
                return Ok((id, KeyPair::from_secret(&sk)?));
            }
            tracing::warn!("host key is missing; creating a new identity");
        }
        let id = b64(&random_bytes::<12>());
        let kp = KeyPair::generate();
        let sk = kp.secret.to_bytes();
        match self.vault.as_ref().map(|v| v.set(&id, &sk)) {
            Some(Ok(())) => {}
            Some(Err(e)) => {
                tracing::warn!("no OS keychain, keeping the host key in the database: {e:#}");
                self.set_meta("host_sk", &sk)?;
            }
            None => self.set_meta("host_sk", &sk)?,
        }
        self.set_meta("host_id", id.as_bytes())?;
        Ok((id, kp))
    }

    pub fn host_name(&self) -> Result<Option<String>> {
        Ok(self
            .meta("host_name")?
            .and_then(|b| String::from_utf8(b).ok()))
    }

    pub fn set_host_name(&self, name: &str) -> Result<()> {
        self.set_meta("host_name", name.as_bytes())
    }

    /// Whether Relay is switched on (the tray toggle). On unless turned off.
    pub fn enabled(&self) -> Result<bool> {
        Ok(self.meta("enabled")?.is_none_or(|v| v == b"1"))
    }

    pub fn set_enabled(&self, on: bool) -> Result<()> {
        self.set_meta("enabled", if on { b"1" } else { b"0" })
    }

    /// Saved autostart preference (`None` until first configured).
    pub fn autostart(&self) -> Result<Option<bool>> {
        Ok(self.meta("autostart")?.map(|v| v == b"1"))
    }

    pub fn set_autostart(&self, on: bool) -> Result<()> {
        self.set_meta("autostart", if on { b"1" } else { b"0" })
    }

    /// Connect a bonded phone over Bluetooth hands-free whenever it comes online (default on, doc 07 §4).
    pub fn calls_bt_auto(&self) -> Result<bool> {
        Ok(self.meta("calls_bt_auto")?.is_none_or(|v| v == b"1"))
    }

    pub fn set_calls_bt_auto(&self, on: bool) -> Result<()> {
        self.set_meta("calls_bt_auto", if on { b"1" } else { b"0" })
    }

    /// What a call does to this computer's media (doc 07 §5): `"pause"` (default), `"lower"`, or `"none"`.
    pub fn call_media(&self) -> Result<String> {
        Ok(match self.meta("call_media")?.as_deref() {
            Some(b"lower") => "lower",
            Some(b"none") => "none",
            _ => "pause",
        }
        .to_owned())
    }

    pub fn set_call_media(&self, mode: &str) -> Result<()> {
        self.set_meta("call_media", mode.as_bytes())
    }

    /// Update channel the user picked: `"stable"`, `"beta"` or `"alpha"`; None follows the installed build.
    pub fn update_channel(&self) -> Result<Option<String>> {
        Ok(self
            .meta("update_channel")?
            .and_then(|b| String::from_utf8(b).ok()))
    }

    pub fn set_update_channel(&self, channel: &str) -> Result<()> {
        self.set_meta("update_channel", channel.as_bytes())
    }

    /// Saved theme preference: `"system"`, `"light"`, or `"dark"`.
    pub fn theme(&self) -> Result<Option<String>> {
        Ok(self.meta("theme")?.and_then(|b| String::from_utf8(b).ok()))
    }

    pub fn set_theme(&self, mode: &str) -> Result<()> {
        self.set_meta("theme", mode.as_bytes())
    }

    pub fn device(&self, id: &str) -> Result<Option<Device>> {
        Ok(self
            .db
            .lock()
            .unwrap()
            .query_row(
                "SELECT id, name, static_pk, paired_at, last_seen FROM devices WHERE id = ?1",
                [id],
                row,
            )
            .optional()?)
    }

    pub fn devices(&self) -> Result<Vec<Device>> {
        let db = self.db.lock().unwrap();
        let mut st = db.prepare(
            "SELECT id, name, static_pk, paired_at, last_seen FROM devices ORDER BY last_seen DESC",
        )?;
        let rows = st
            .query_map([], row)?
            .collect::<rusqlite::Result<Vec<_>>>()?;
        Ok(rows)
    }

    /// Pairing again from the same phone replaces its old key.
    pub fn add_device(&self, id: &str, name: &str, static_pk: &[u8; 32]) -> Result<()> {
        let t = now();
        self.db.lock().unwrap().execute(
            "INSERT OR REPLACE INTO devices (id, name, static_pk, paired_at, last_seen) VALUES (?1, ?2, ?3, ?4, ?4)",
            params![id, name, &static_pk[..], t],
        )?;
        Ok(())
    }

    pub fn touch(&self, id: &str, name: &str) -> Result<()> {
        self.db.lock().unwrap().execute(
            "UPDATE devices SET last_seen = ?2, name = ?3 WHERE id = ?1",
            params![id, now(), name],
        )?;
        Ok(())
    }

    pub fn remove_device(&self, id: &str) -> Result<bool> {
        Ok(self
            .db
            .lock()
            .unwrap()
            .execute("DELETE FROM devices WHERE id = ?1", [id])?
            > 0)
    }

    /// Run commands as `(id, name, command)`, in the order the person added them.
    pub fn commands(&self) -> Result<Vec<(i64, String, String)>> {
        let db = self.db.lock().unwrap();
        let mut st = db.prepare("SELECT id, name, command FROM commands ORDER BY position, id")?;
        let rows = st
            .query_map([], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)))?
            .collect::<rusqlite::Result<Vec<_>>>()?;
        Ok(rows)
    }

    /// Adds a command (`id: None`) at the end, or changes one in place.
    pub fn save_command(&self, id: Option<i64>, name: &str, command: &str) -> Result<()> {
        let db = self.db.lock().unwrap();
        match id {
            Some(id) => db.execute(
                "UPDATE commands SET name = ?2, command = ?3 WHERE id = ?1",
                params![id, name, command],
            )?,
            None => db.execute(
                "INSERT INTO commands (name, command, position)
                 VALUES (?1, ?2, (SELECT COALESCE(MAX(position), 0) + 1 FROM commands))",
                params![name, command],
            )?,
        };
        Ok(())
    }

    pub fn remove_command(&self, id: i64) -> Result<()> {
        self.db
            .lock()
            .unwrap()
            .execute("DELETE FROM commands WHERE id = ?1", [id])?;
        Ok(())
    }
}

fn row(r: &rusqlite::Row) -> rusqlite::Result<Device> {
    let pk: Vec<u8> = r.get(2)?;
    Ok(Device {
        id: r.get(0)?,
        name: r.get(1)?,
        static_pk: pk.try_into().unwrap_or([0; 32]),
        paired_at: r.get(3)?,
        last_seen: r.get(4)?,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Arc;

    #[derive(Default, Clone)]
    struct FakeVault(Arc<Mutex<Option<Vec<u8>>>>, bool);

    impl Vault for FakeVault {
        fn get(&self, _: &str) -> Result<Option<Vec<u8>>> {
            if self.1 {
                anyhow::bail!("locked")
            }
            Ok(self.0.lock().unwrap().clone())
        }
        fn set(&self, _: &str, s: &[u8]) -> Result<()> {
            if self.1 {
                anyhow::bail!("locked")
            }
            *self.0.lock().unwrap() = Some(s.to_vec());
            Ok(())
        }
    }

    #[test]
    fn identity_is_stable() {
        let s = Store::memory().unwrap();
        let (a, ka) = s.identity().unwrap();
        let (b, kb) = s.identity().unwrap();
        assert_eq!(a, b);
        assert_eq!(ka.public, kb.public);
    }

    #[test]
    fn identity_lives_in_the_vault() {
        let v = FakeVault::default();
        let s = Store::init(
            Connection::open_in_memory().unwrap(),
            Some(Box::new(v.clone())),
        )
        .unwrap();
        let (id, k) = s.identity().unwrap();
        assert!(
            s.meta("host_sk").unwrap().is_none(),
            "secret must not be in the database"
        );
        assert!(v.0.lock().unwrap().is_some());
        let (id2, k2) = s.identity().unwrap();
        assert_eq!((id, k.public), (id2, k2.public));
    }

    #[test]
    fn locked_vault_never_mints_a_new_identity() {
        let v = FakeVault::default();
        let s = Store::init(
            Connection::open_in_memory().unwrap(),
            Some(Box::new(v.clone())),
        )
        .unwrap();
        s.identity().unwrap();
        let s = Store {
            vault: Some(Box::new(FakeVault(v.0.clone(), true))),
            ..s
        };
        assert!(s.identity().is_err());
    }

    #[test]
    fn devices_and_settings_round_trip() {
        let s = Store::memory().unwrap();
        s.add_device("p1", "Pixel", &[3; 32]).unwrap();
        assert_eq!(s.device("p1").unwrap().unwrap().static_pk, [3; 32]);
        assert_eq!(s.devices().unwrap().len(), 1);
        assert!(s.remove_device("p1").unwrap());
        assert!(s.device("p1").unwrap().is_none());
        assert!(s.enabled().unwrap());
        s.set_enabled(false).unwrap();
        assert!(!s.enabled().unwrap());
        assert_eq!(s.autostart().unwrap(), None);
        s.set_autostart(true).unwrap();
        assert_eq!(s.autostart().unwrap(), Some(true));
        assert_eq!(s.theme().unwrap(), None);
        s.set_theme("dark").unwrap();
        assert_eq!(s.theme().unwrap().as_deref(), Some("dark"));
    }

    #[test]
    fn commands_keep_their_order() {
        let s = Store::memory().unwrap();
        s.save_command(None, "Sleep", "systemctl suspend").unwrap();
        s.save_command(None, "Lock", "loginctl lock-session")
            .unwrap();
        let list = s.commands().unwrap();
        assert_eq!(list.len(), 2);
        assert_eq!(list[0].1, "Sleep");
        s.save_command(Some(list[0].0), "Suspend", "systemctl suspend")
            .unwrap();
        assert_eq!(s.commands().unwrap()[0].1, "Suspend");
        s.remove_command(list[0].0).unwrap();
        assert_eq!(s.commands().unwrap().len(), 1);
    }

    #[test]
    fn file_store_round_trip_and_cleanup() {
        let dir = std::env::temp_dir().join(format!("relay-store-file-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let db_path = dir.join("relay.db");

        let (id, pk) = {
            let s = Store::open(&db_path, false).unwrap();
            let (id, kp) = s.identity().unwrap();
            s.set_host_name("Workstation").unwrap();
            s.add_device("p1", "Pixel", &[7; 32]).unwrap();
            (id, kp.public)
        }; // Drop Store / SQLite connection before reopening or removing files (required on Windows).

        {
            let s = Store::open(&db_path, false).unwrap();
            let (id2, kp2) = s.identity().unwrap();
            assert_eq!(id, id2);
            assert_eq!(pk, kp2.public);
            assert_eq!(s.host_name().unwrap().as_deref(), Some("Workstation"));
            assert_eq!(s.device("p1").unwrap().unwrap().static_pk, [7; 32]);
        } // Drop Store before remove_dir_all so Windows releases open SQLite/WAL handles.

        std::fs::remove_dir_all(&dir).unwrap();
    }
}
