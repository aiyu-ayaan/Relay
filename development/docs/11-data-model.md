# Relay: data model

Nothing leaves the paired devices. Desktop: one SQLite file. Android: Room for records, DataStore for settings,
an AES-GCM vault (key in Android Keystore) for the identity key.

## 1. Desktop (`relay.db`, `rusqlite`, migrations in `relay-service/migrations/`)

```sql
CREATE TABLE identity (            -- exactly one row
  host_id     TEXT PRIMARY KEY,    -- random 128-bit, hex
  name        TEXT NOT NULL,       -- defaults to the hostname
  public_key  BLOB NOT NULL,       -- X25519; the secret key is in the OS keychain
  created_at  INTEGER NOT NULL
);

CREATE TABLE devices (             -- paired phones
  device_id   TEXT PRIMARY KEY,
  name        TEXT NOT NULL,
  public_key  BLOB NOT NULL,       -- pinned
  os          TEXT,
  bt_mac      TEXT,                -- set after Bluetooth bonding
  features    TEXT NOT NULL,       -- JSON: per-device switches {"notif":true,"input":false,...}
  paired_at   INTEGER NOT NULL,
  last_seen   INTEGER,
  last_addrs  TEXT                 -- JSON list, for diagnostics
);

CREATE TABLE settings (key TEXT PRIMARY KEY, value TEXT NOT NULL);   -- JSON values

CREATE TABLE commands (            -- run-command entries, defined on the desktop only; landed as migration 2
  id INTEGER PRIMARY KEY, name TEXT NOT NULL, command TEXT NOT NULL, position INTEGER NOT NULL
);

CREATE TABLE transfers (
  xfer TEXT PRIMARY KEY, device_id TEXT NOT NULL, direction TEXT NOT NULL,  -- in | out
  name TEXT NOT NULL, size INTEGER NOT NULL, bytes INTEGER NOT NULL,
  state TEXT NOT NULL,             -- active | parked | done | failed | declined
  path TEXT, started_at INTEGER NOT NULL, finished_at INTEGER
);

CREATE TABLE contacts (            -- cache from contacts.sync, replaced as a whole per revision
  device_id TEXT NOT NULL, contact_id TEXT NOT NULL, name TEXT NOT NULL,
  numbers TEXT NOT NULL,           -- JSON, normalized E.164 where possible
  PRIMARY KEY (device_id, contact_id)
);
CREATE TABLE contacts_rev (device_id TEXT PRIMARY KEY, rev TEXT NOT NULL);

CREATE TABLE calls (               -- calls handled on this desktop only (not the phone's call log)
  id INTEGER PRIMARY KEY, device_id TEXT NOT NULL, number TEXT, name TEXT,
  direction TEXT NOT NULL, answered_here INTEGER NOT NULL, started_at INTEGER NOT NULL, duration_s INTEGER
);
```

Landed settings live in the store's `meta` key/value table (`relay-store`): `autostart` and `calls_bt_auto` (`1`
or `0`; absent means on: connect a bonded phone over Bluetooth hands-free when it comes online), `theme`
(`system`, `light`, `dark`), `call_media` (`pause`, `lower`, `none`; absent means `pause`: what a call does to this
computer's media, doc 07 §5). The phone's Bluetooth address is not stored: the desktop finds it among BlueZ's bonded
hands-free devices by the name the phone sends in `calls.bt_status`.

**In memory only**: pairing secrets (5 min), mirrored notifications (snapshot re-sent on reconnect), paused media
player ids, saved volume during a call, partial-transfer buffers.

`ON DELETE` rules: forgetting a device deletes its rows in `transfers`, `contacts`, `contacts_rev` and `calls`.

## 2. Android (`:core`)

**Room `RelayDatabase`** (schemas exported to `apps/android/core/schemas/`):

| Entity | Fields |
|---|---|
| `HostEntity` | `hostId` (PK), `name`, `publicKey`, `os`, `btMac?`, `features` (JSON), `pairedAt`, `lastSeen?`, `lastAddrs` (JSON), `port` |
| `TransferEntity` | planned; until Room lands (contacts, SMS) transfers live in `filesDir/transfers.json`, see below |
| `NotifRuleEntity` | `packageName` (PK), `mirror` (bool) |

**`transfers.json`** (`:feature:share` `Transfers`): a JSON array, newest first, at most 100 entries (finished ones
are dropped oldest first; unfinished ones are kept). Fields: `id` (current `xfer`), `computerId`, `computerName`,
`outgoing`, `name`, `size`, `bytes`, `state` (`Active`, `Waiting`, `Done`, `Failed`, `Cancelled`), `uri?` (a receive's
Downloads entry, pending until `Done`), `at` (epoch ms: started, then finished). Written on state changes only, on
one IO thread, through a temp file and rename; progress stays in memory. After a restart unfinished sends become
`Failed` and unfinished receives `Waiting`. Chosen over Room for about 100 rows: no new dependency or annotation
processor in an always-on app.

**DataStore `settings`**: `serviceEnabled` (tile state), `dynamicColor`, `receiveFolderUri?`, `autoUpdate`,
`onboardingDone`, `contactsRev`.

**Vault**: device id, X25519 secret key, paired computers, and lightweight settings (`enabled`, `dynamicColor`, `onboarded`, `blockedNotifApps` for the default-allow per-app notification list), AES-GCM encrypted with a Keystore key (`setIsStrongBoxBacked(true)` when
available). Excluded from backup and device transfer.

## 3. Identifiers

- `host_id`, `device_id`, `xfer`: 128-bit random, lowercase hex.
- Notification keys: Android's `StatusBarNotification.key`, opaque to the desktop.
- Contact numbers are normalized with `libphonenumber` on the phone before sending, so the desktop matches caller
  numbers without its own phone-number library.
