# Phone and computer sync

Cairn keeps the Android app and the Windows/Linux app in step over your own Wi-Fi or a USB cable, with optional Bluetooth fallback on Windows and Android. There is no server, account or internet relay: paired devices talk directly through an encrypted channel only they can open.

## Is it synced?

Every main page on both devices shows a sync symbol. A tick means everything has reached the connected device. A number is how many changes still have to go. Turning arrows mean it is working, and a warning triangle means something needs you. Tap it for the sync page, which shows:

- one sentence that says where things stand, with **Sync now** and **Pause sync**
- each paired device: how it is connected, when it last synced, changes still to send and files not received yet
- each way to connect (Wi-Fi, USB cable, Bluetooth), whether it could work right now, and what to do if not
- recent activity, such as "Received 3 items from Desk"

Both devices need Cairn 0.8.0 or newer. An older version says **Update Cairn on both devices to the same version** and leaves the vault alone.

## Over a USB cable

A cable is the fastest route, needs no Wi-Fi and never leaves your desk.

1. Connect the phone to the computer with a USB data cable.
2. On the phone, turn on **USB tethering** in Android settings. **Sync with computer > USB cable** has a shortcut.
3. Unlock Cairn on both. Paired devices connect by themselves and the cable takes over from Wi-Fi. To pair a new computer, choose **USB cable > Pair a computer** on the phone and open pairing on the computer.

Tethering creates a small private network on the cable. The phone listens on that address only, never on Wi-Fi or mobile data, and the computer opens the connection, so a firewall on the computer does not get in the way. While tethering is on, the computer can also use the phone's internet connection; turn it off when you are done. The computer recognises Android's USB network adapters on Windows and Linux.

## Setting up a new device with your existing vault

On a new Windows PC or Android phone, choose **Use an existing vault** on the welcome screen. No empty vault or new password is needed first.

1. Unlock Cairn on the device that already has the vault. Open **Settings > Devices and sync** on a computer or **Settings > Sync with computer** on Android, then choose **Set up another device**.
2. On the new device, enter the transfer address shown on the existing device and choose **Connect over Wi-Fi**. Both devices must be on the same local network.
3. Compare the six-digit code on both screens and approve only if it matches. The offer expires after two minutes; locking the existing device cancels it.
4. Unlock the received vault with the **existing master password**. The vault and a fresh device identity are saved together, with the existing device already paired for ongoing sync. An existing local vault is never overwritten by this setup flow.

The transfer sends the encrypted vault, not its password, derived key, or the source device's private identity. The new device derives the vault key locally from the password. Later password changes remain local to each device, as with ordinary sync. Both devices need Cairn 0.7.0 or newer for direct setup.

## Optional Bluetooth fallback (Windows and Android)

Bluetooth Classic/RFCOMM is an alternative when Wi-Fi is unavailable. Pair the devices in their **system Bluetooth settings** first. Cairn does not scan for nearby devices or request location access. Compatible Bluetooth Classic adapters are required; a BLE-only device is insufficient.

- **New-device setup:** on the existing device's transfer screen choose **Also allow Bluetooth**. On the new device choose **Connect over Bluetooth**, then select the system-paired device. Compare Cairn's code and unlock with the same existing password as above.
- **Existing vaults:** enable **Bluetooth fallback** in Cairn's sync settings on both devices. For an initial Bluetooth-only Cairn pairing, open pairing on the computer and choose **Pair computer over Bluetooth** on Android.
- **Already paired in Cairn:** no second Cairn pairing is needed. The app tries Wi-Fi first on connection, then Bluetooth if Wi-Fi fails. A working Bluetooth session stays connected until it ends; a subsequent connection tries Wi-Fi first again.

Wi-Fi and Bluetooth share one device key, one trusted-device entry, and one merge base. A Bluetooth endpoint is associated only after its Noise key matches the trusted device; a similarly named system-paired device cannot inherit the pairing. Removing the device revokes both routes. Turning off Bluetooth fallback keeps the Wi-Fi pairing. Bluetooth permission on Android is requested only when you choose to use Bluetooth. Both transports stop when the vault locks.

Linux retains Wi-Fi setup and sync; native Bluetooth transport is currently implemented for Windows and Android. Real radio interoperability still needs validation on a physical Windows/Android pair; automated fallback tests use a second stream with the same wire protocol.

## Pairing two devices that already have vaults

1. On the computer, open **Settings > Devices and sync > Pair a phone or computer**. Pairing stays open for two minutes.
2. On the phone, open **Settings > Sync with computer > Look for computers** and choose the computer. If it is not listed (some routers block discovery), choose **Enter the computer's address** and type the address shown on the computer, for example `192.168.1.20:47812`.
3. Both screens show the same six-digit code. Confirm on both only if the codes match.

The first sync copies whatever each device is missing. After that, every time Cairn is unlocked on both devices they connect automatically. While both stay open, changes appear on the other device within about a second. If one is locked, it catches up the next time both are unlocked.

On Windows, the first time sync starts, Windows Firewall asks whether Cairn may use **private networks**. Allow it, or the phone cannot connect. Public networks are not needed.

Two computers can also be paired with each other: open pairing on one, then use **Pair** next to it in the other's list (or **Pair with another computer by address**).

## What gets merged, and how duplicates are avoided

Every record already has a random ID (a UUID) on whichever device created it. Sync compares records by ID and by a SHA-256 hash of the record's exact encoded bytes. The initiating device also stores, per paired device, the list of hashes both agreed on at the end of the last sync (the *base*). For each record it compares the local copy, the remote copy and the base:

| This device | Other device | Last agreed | Result |
| --- | --- | --- | --- |
| same as other | same as this | anything | already in sync |
| has it | missing | missing | new here: copied over |
| has it | missing | same as this | deleted there: deleted here |
| has it, changed | missing | different | edited here after the other deleted it: the edit is kept and copied back |
| changed | unchanged | same as other | copied over |
| unchanged | changed | same as this | copied here |
| changed | changed | different from both | newest edit wins; the other password goes into password history, files from both sides are kept, and if both rewrote the text the older text is kept as a separate "(other version)" note |

This is what makes the four-items-on-the-phone, one-on-the-PC example come out right: the first sync has no base, so every item is new on one side and gets copied, giving both devices all five. Deleting one later does not bring it back, because the base shows it existed and was removed. Each item is identified by its ID, so an item never appears twice because of sync.

Items that were created separately but are identical (for example the same CSV imported on both devices before pairing) are detected by content when they are new on both sides. They collapse into one copy, keeping the smaller ID.

Records open in an editor on the phone are left alone until the editor closes, so sync never changes text under your cursor. The computer accepts the change and merges it when its editor saves: only the fields you edited there replace the ones from the phone. Password changes still need **Save**; sync never commits an unsaved password.

Merging is three-way and keyed by content hashes, not clocks. A wrong clock on one device can only affect which side wins when both changed the same item; it never causes lost items or duplicates. Folder renames, Trash and favourites are ordinary record changes and merge the same way.

With three devices (phone, desktop, laptop), each pair keeps its own base. A deletion on any device reaches the others through whichever device they sync with.

## Attached files

Records sync first. Files follow, smallest first, in 1 MiB pieces between record rounds, so an edit still arrives within about a second while a video is copying. An interrupted file continues where it stopped, even after a restart. Each piece is checked against the file's own key before it is stored.

Leave the phone on the sync page during a long transfer: it keeps the screen on and does not lock until the files finish. On any other page the usual idle lock applies and the file continues next time. A phone always keeps 256 MB free and says so when files are waiting for space.

If the network drops, the phone tries again after a few seconds and the computer lets it straight back in.

## Security design

**Identity.** On first use each device creates an X25519 key pair. The private key is stored in `sync.cairn`, beside the vault, encrypted with the vault key in the same `CAIRN001` envelope (Argon2id + AES-256-GCM). It cannot be read while Cairn is locked, and it is never included in backups, CSV exports or transfers, so it cannot be cloned onto another device.

**Channel.** Connections use the Noise protocol framework, pattern `Noise_XX_25519_ChaChaPoly_SHA256`, with prologue `cairn-sync/1`. It provides mutual authentication, forward secrecy and encryption of everything after the first handshake message. The phone checks the computer's key before revealing its own identity. After pairing, a device accepts a connection only from a key it paired with. Frames carry a 2-byte length; application messages are split into frames of up to 65,535 bytes and limited to 16 MiB.

**Pairing.** Pairing must be opened deliberately on the computer, and it closes after two minutes or one successful pairing. After the handshake, the computer commits to a random nonce (sends its SHA-256), the phone sends its own nonce, and the computer reveals its nonce. Both screens show six digits derived from SHA-256 over the handshake hash and both nonces. Because the commitment is fixed before the other nonce is known, someone relaying the connection cannot try keys until the codes match. They get one guess in a million per attempt, and each attempt shows a mismatched code to you. You confirm on both devices; only then are keys stored.

**Scope.** Network connections are refused to and from anything except private (RFC 1918), link-local, loopback, carrier-grade NAT (100.64/10) and IPv6 unique-local addresses. Discovery uses mDNS/DNS-SD service `_cairn-sync._tcp`, advertising only a device name, a short device ID and a port. Ordinary phone sync dials paired computers while unlocked. A phone listens on Wi-Fi only while its user has **Set up another device** open. While sync is set up and the vault is unlocked it also listens on a USB tethering network, on that address only. Bluetooth endpoints are system-paired devices, authenticated again using Cairn's Noise identity.

**Data in transit.** Records travel inside the encrypted channel using the same binary record format as the vault file. Each device re-encrypts what it receives under its own master password. The master password and vault key are never sent; the two devices can use different master passwords.

**Validation.** Every received record is parsed with the same strict decoder as the vault (UTF-8, lengths, limits, UUIDs, no trailing bytes). Updates apply only if the receiving vault has not changed since the request (a version check). Otherwise the round simply repeats. A save failure leaves the previous committed vault in place.

### What it does not protect against

- A paired device is fully trusted with your vault. Remove lost or retired devices in **Devices and sync** (computer) or **Sync with computer** (phone) on the remaining devices.
- Someone with your unlocked computer or phone can see everything, as before.
- Anyone on the network can see that two devices are exchanging encrypted traffic, roughly how much, and the advertised device name.
- Sync is not a backup. A mistaken deletion syncs too; items in Trash can still be restored until deleted permanently. Keep an encrypted backup.
- The phone requests `INTERNET` for local sockets and optional `BLUETOOTH_CONNECT` for system-paired RFCOMM connections (`BLUETOOTH` on Android 11 and earlier). It requests no location, Bluetooth scan/advertise/admin, or Wi-Fi-state permissions. Nearby-device permission is requested only when Bluetooth is selected.
- This design has not been independently audited.

## Protocol reference

This is protocol 2. The computer listens on the first free port of 47812, 38512, 28712 and 21846, because Windows can reserve blocks of ports for Hyper-V, WSL or Docker; the phone tries the same list when a saved address stops answering. On a USB network the phone listens on 47813. The device that opens a USB connection is the computer, but the phone still starts the handshake and drives the protocol.

Both implementations follow the same specification: `desktop/crates/cairn-core/src/{channel,wire,merge,hub}.rs` (Rust) and `app/src/main/java/app/cairn/notes/{NoiseXX,SyncWire,SyncMerge,SyncClient}.java` (Android).

Messages are one type byte followed by big-endian fields; strings are a 32-bit length and UTF-8; records are a 32-bit length and the record encoding used inside the vault.

| Type | Name | Body | Sent by |
| --- | --- | --- | --- |
| 1 | Hello | protocol u32, name, pairing u8 | both, first |
| 2 | PairCommit | SHA-256 of responder nonce | responder |
| 3 | PairNonce | 32-byte nonce | both |
| 4 / 5 | PairConfirm / PairReject | none | both |
| 6 / 7 | GetManifest / Manifest | version u64, count, (id, 32-byte hash)... | initiator / responder |
| 8 / 9 | GetRecords / Records | ids / records | initiator / responder |
| 10 / 11 | Apply / Applied | if-version, records, deleted ids / ok u8, version | initiator / responder |
| 12 | Changed | none | responder, after a local change |
| 13 / 14 | Ping / Pong | none | either, every 15 s idle |
| 15 / 16 | Locked / Error | none / message | either |
| 17 / 18 | GetFiles / Files | none / ids held, (id, next piece u32) still wanted | initiator / responder |
| 19 / 20 | GetChunk / Chunk | id, piece / id, piece, encrypted bytes (empty when gone) | initiator / responder |
| 21 / 22 | PutChunk / ChunkStored | id, piece, encrypted bytes / ok u8 | initiator / responder |
| 23 | Synced | version u64, ids left out | initiator, when both agree |

A round: the initiator asks for the manifest, plans with its local manifest and the base, fetches the records it needs, resolves duplicates and conflicts, sends one Apply, applies its own side, and stores the new base. If either side changed in between, the round repeats (up to four times).

## Tests

- `setup_peer` and `SetupTransferTest` exercise real Java-to-Rust and Rust-to-Java setup, matching approval codes and opening the transferred vault with its existing password. Rejection tests verify that no vault is exported and no pairing is saved before approval.
- `DeviceSetupTest` and desktop vault tests check fresh setup, encrypted installation, saved device identity, and refusal to replace an existing vault.
- `SyncFallbackTest` drops the Wi-Fi connection, carries the same Noise sync protocol over an injected secondary stream, and checks continuing updates with one pairing and the original merge base. It tests transport selection without claiming radio validation.
- The new encrypted sync-state format reads existing `CSYNC001` pairings and writes `CSYNC002` with the optional Bluetooth preference and per-peer endpoint. Old keys and merge bases are retained.

- `desktop/crates/cairn-core`: unit tests for the format, merge table, channel and state; `tests/hub.rs` runs two engines over loopback (pairing, first sync, live change, deletion, reconnect after offline edits, refusal of unpaired devices).
- `app/src/test/.../SyncVectorsTest`: the Android code reproduces the Rust Noise handshake, transport ciphertext, record bytes and hashes byte for byte, and opens a vault written by the desktop.
- `app/src/test/.../SyncMergeTest`: the same merge scenarios on Android.
- `app/src/test/.../SyncInteropTest`: the phone's sync client pairs and syncs with the real Rust engine over a socket (`cargo build -p cairn-core --example peer` first). It checks matching codes, union without duplicates, a live change and a deletion.
