# Phone and computer sync

Cairn keeps the Android app and the Windows/Linux app in step over your own Wi-Fi. There is no server, account or internet relay: paired devices talk directly on the local network, through an encrypted channel only they can open.

## Using it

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
| changed | changed | different from both | newest edit wins; the other version's password goes into password history |

This is what makes the four-items-on-the-phone, one-on-the-PC example come out right: the first sync has no base, so every item is new on one side and gets copied, giving both devices all five. Deleting one later does not bring it back, because the base shows it existed and was removed. Each item is identified by its ID, so an item never appears twice because of sync.

Items that were created separately but are identical (for example the same CSV imported on both devices before pairing) are detected by content when they are new on both sides. They collapse into one copy, keeping the smaller ID.

Records open in an editor are left alone until the editor closes, so sync never changes text under your cursor. Password changes still need **Save changes**; sync never commits an unsaved password.

Merging is three-way and keyed by content hashes, not clocks. A wrong clock on one device can only affect which side wins when both changed the same item; it never causes lost items or duplicates. Folder renames, Trash and favourites are ordinary record changes and merge the same way.

With three devices (phone, desktop, laptop), each pair keeps its own base. A deletion on any device reaches the others through whichever device they sync with.

## Security design

**Identity.** On first use each device creates an X25519 key pair. The private key is stored in `sync.cairn`, beside the vault, encrypted with the vault key in the same `CAIRN001` envelope (Argon2id + AES-256-GCM). It cannot be read while Cairn is locked, and it is never included in backups, CSV exports or transfers, so it cannot be cloned onto another device.

**Channel.** Connections use the Noise protocol framework, pattern `Noise_XX_25519_ChaChaPoly_SHA256`, with prologue `cairn-sync/1`. It provides mutual authentication, forward secrecy and encryption of everything after the first handshake message. The phone checks the computer's key before revealing its own identity. After pairing, a device accepts a connection only from a key it paired with. Frames carry a 2-byte length; application messages are split into frames of up to 65,535 bytes and limited to 16 MiB.

**Pairing.** Pairing must be opened deliberately on the computer, and it closes after two minutes or one successful pairing. After the handshake, the computer commits to a random nonce (sends its SHA-256), the phone sends its own nonce, and the computer reveals its nonce. Both screens show six digits derived from SHA-256 over the handshake hash and both nonces. Because the commitment is fixed before the other nonce is known, someone relaying the connection cannot try keys until the codes match. They get one guess in a million per attempt, and each attempt shows a mismatched code to you. You confirm on both devices; only then are keys stored.

**Scope.** Connections are refused to and from anything except private (RFC 1918), link-local, loopback, carrier-grade NAT (100.64/10) and IPv6 unique-local addresses. Discovery uses mDNS/DNS-SD service `_cairn-sync._tcp`, advertising only a device name, a short device ID and a port. Phones never listen for connections; they only dial paired computers while unlocked.

**Data in transit.** Records travel inside the encrypted channel using the same binary record format as the vault file. Each device re-encrypts what it receives under its own master password. The master password and vault key are never sent; the two devices can use different master passwords.

**Validation.** Every received record is parsed with the same strict decoder as the vault (UTF-8, lengths, limits, UUIDs, no trailing bytes). Updates apply only if the receiving vault has not changed since the request (a version check). Otherwise the round simply repeats. A save failure leaves the previous committed vault in place.

### What it does not protect against

- A paired device is fully trusted with your vault. Remove lost or retired devices in **Devices and sync** (computer) or **Sync with computer** (phone) on the remaining devices.
- Someone with your unlocked computer or phone can see everything, as before.
- Anyone on the network can see that two devices are exchanging encrypted traffic, roughly how much, and the advertised device name.
- Sync is not a backup. A mistaken deletion syncs too; items in Trash can still be restored until deleted permanently. Keep an encrypted backup.
- The phone now requests Android's `INTERNET` permission, because Android requires it to open any socket, even a local one. Cairn only connects to local-network addresses (checked in code). It requests no location, Bluetooth or Wi-Fi state permissions.
- This design has not been independently audited.

## Protocol reference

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

A round: the initiator asks for the manifest, plans with its local manifest and the base, fetches the records it needs, resolves duplicates and conflicts, sends one Apply, applies its own side, and stores the new base. If either side changed in between, the round repeats (up to four times).

## Tests

- `desktop/crates/cairn-core`: unit tests for the format, merge table, channel and state; `tests/hub.rs` runs two engines over loopback (pairing, first sync, live change, deletion, reconnect after offline edits, refusal of unpaired devices).
- `app/src/test/.../SyncVectorsTest`: the Android code reproduces the Rust Noise handshake, transport ciphertext, record bytes and hashes byte for byte, and opens a vault written by the desktop.
- `app/src/test/.../SyncMergeTest`: the same merge scenarios on Android.
- `app/src/test/.../SyncInteropTest`: the phone's sync client pairs and syncs with the real Rust engine over a socket (`cargo build -p cairn-core --example peer` first). It checks matching codes, union without duplicates, a live change and a deletion.
