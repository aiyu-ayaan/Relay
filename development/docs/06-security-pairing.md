# Relay: security and pairing

Pairing works exactly like Switchboard (`../Switchboard/development/devdocs/security-pairing.md`): **scan a QR code
or type a 12-character code**. The crypto is copied from Switchboard's `core/src/crypto.rs` into
`crates/relay-core`, with Relay's own labels so a Switchboard secret can never pair Relay and the reverse.

## 1. Identities

- **Desktop**: random host id and a static X25519 key pair. The secret key is stored in the OS keychain (Secret
  Service on Linux, Credential Manager on Windows); the database keeps only the public key. A missing or locked
  keychain makes Relay refuse to start instead of creating a new identity, so phones stay paired (Switchboard rule).
  Headless fallback: the database file with `0600` permissions.
- **Phone**: random device id and a static X25519 key pair in an AES-GCM vault whose key lives in the Android
  Keystore (StrongBox when present). `android:allowBackup="false"` and data extraction rules exclude it.
- **Fingerprint**: first 6 bytes of SHA-256(public key), shown as `D009 71DB 4803` on both sides for a visual check.

## 2. Pairing flow

1. On the desktop: **Devices, Pair a phone** (or tray **Pair a phone**). A single-use secret is created, valid for
   **5 minutes and 5 wrong attempts**. The window shows the QR code and the typed code side by side.
2. On the phone: **Your devices, Add a computer** shows two choices, **Scan QR code** (CameraX plus ML Kit barcode
   scanning, same as Switchboard's `ScanScreen`) or **Enter code**. A computer found on mDNS is listed above them;
   tapping it opens code entry with the host pre-selected.
3. Handshake (§3) with the pairing secret mixed in. Success on both sides shows the fingerprint and the other
   device's name; the phone asks for the post-pairing permissions in context ([`08-android.md`](08-android.md) §3).

**QR payload:**

```
relay://pair?v=1&id=<host id>&n=<name>&k=<host pk>&t=<32-byte token, base64url>&a=<ip1,ip2>&p=<port>
```

The token is the PSK and the QR also pins the host key.

**Typed code:** 12 characters from `ABCDEFGHJKMNPQRSTUVWXYZ23456789` shown as `XXXX-XXXX-XXXX` (about 59 bits).
`PSK = SHA-256("relay/code" ‖ code)`. The phone learns the host key from mDNS TXT `k`; a forged key cannot pair
because the PSK is mixed into the session keys.

## 3. Handshake (`relay-core/src/crypto.rs`)

1. Phone sends `ClientHello {mode: pair_qr | pair_code | resume, device_id, static_pk, eph_pk}`.
2. Desktop checks the mode (resume requires the device's pinned key) and replies
   `ServerHello::Accept {host_id, host_name, eph_pk}` or `Reject {reason}`.
   On resume the phone drops the connection, without sending a frame, when `host_id` is not the computer it
   dialled: another Relay now answers that address (reinstall, reused DHCP lease), so it tries the next address.
3. Both derive
   `HKDF-SHA256(salt = psk, ikm = DH(e_p,s_h) ‖ DH(e_p,e_h) ‖ DH(s_p,s_h), info = "relay/v1" ‖ SHA-256(transcript))`
   into two ChaCha20-Poly1305 keys, one per direction. `psk` is 32 zero bytes on resume.
4. The phone's first encrypted frame must be `hello`. Failure to decrypt it means a wrong secret or an impostor:
   count a failure and close.

Frames use an implicit 64-bit counter as the nonce, so replayed, dropped or reordered frames fail. Forward secrecy
comes from the ephemeral keys. Sessions rekey after 2^32 frames or 24 h (whichever first) by reconnecting.

## 4. Bluetooth bonding for calls

Call continuity needs a classic Bluetooth bond, which is separate from Relay pairing:

1. When the user presses **Set up** on the desktop, it makes its adapter pairable and discoverable for 2 minutes
   (BlueZ `Adapter1.Discoverable`) and sends `calls.bt {mac, name, bond:true}` over the encrypted link.
2. The phone validates the address (`BluetoothAdapter.checkBluetoothAddress`) and calls
   `getRemoteDevice(mac).createBond()` (needs `BLUETOOTH_CONNECT`, asked with the calls permissions after pairing; phones paired earlier grant it from
   Settings, **Calls on your computer**).
   A `calls.bt` without `bond` only asks for `calls.bt_status`; it never starts bonding.
3. Both OSes show their numeric comparison prompt; the user confirms the same six digits on both. Relay does not
   auto-confirm: the OS prompts stay authoritative. Mirroring the digits inside Relay's own UI would need the
   pairing-request broadcast on Android and Relay's own BlueZ agent on Linux, which competes with the desktop's
   agent (*verify*, S1); the MVP only explains the step.
4. When the bond completes (`ACTION_BOND_STATE_CHANGED`), the phone sends `calls.bt_status {bonded:true, name}`
   with its own Bluetooth name; the desktop matches that name among bonded hands-free phones and connects HFP only.

Because the MAC address arrives over an authenticated channel, a nearby attacker cannot swap in their own device
without the user seeing a mismatched name and passkey.

## 5. Revocation

- Desktop **Forget** deletes the device, sends `revoked`, and offers to remove the Bluetooth bond too.
- Phone **Forget this computer** sends `unpair`; the desktop deletes it.

## 6. What a paired phone may do (desktop permissions)

| Capability | Default | Where to change |
|---|---|---|
| Notifications, clipboard, share, media, battery, find, calls | On | Desktop Settings, per device |
| Run commands | On, but only commands the desktop user defined | Desktop Settings, Commands |
| Lock the computer | On | Per device |
| Remote input (1.0) | **Off**: typing can open a terminal | Desktop Settings, per device |
| Browse phone files (1.0) | Off until the phone grants storage access | Phone |

Files received always land in `Downloads/Relay` (desktop) or the chosen folder via MediaStore/SAF (phone). Paths
from the peer are never trusted ([`05-protocol.md`](05-protocol.md) §6). Artwork URLs from media players are
fetched only for `file://` and public `http(s)` addresses, no redirects, max 512 KiB (Switchboard rule).

## 7. What a paired computer may do (phone permissions)

| Capability | Default | Where to change |
|---|---|---|
| Request screen capture (mirroring) | **Consent per session**: Android `MediaProjection` prompt every time | Phone system prompt; stops on window close or disconnect |
| Launch launcher apps on the phone | **Off** until the phone grants **Open apps from your computer** (`SYSTEM_ALERT_WINDOW`) | Phone Settings, **Open apps from your computer** (Android "Display over other apps") |

Screen capture is view-only and requires the user to approve Android's system `MediaProjection` consent dialog on
each session; without `SYSTEM_ALERT_WINDOW` the prompt is delivered via a notification. App launching is limited to
the phone's launcher apps and is gated by the one-time **Open apps from your computer** (`SYSTEM_ALERT_WINDOW`)
grant that allows the background activity start.

## 8. Known limits

- The TLS certificate is not pinned; it only hides metadata. Inner keys are pinned, so an interceptor still cannot
  read or forge frames.
- Typed codes are about 59 bits; brute force within the 5-minute window is out of reach. QR has 256 bits.
- Notification content is decrypted on the desktop and shown by the desktop notification server, so other local
  apps that read desktop notifications can see it. Per-app allow list and "hide content on lock screen" mitigate.
