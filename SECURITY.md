# Security model

Cairn 0.8.0-rc.1 has not had an independent security audit. Hardware biometrics, autofill, camera transfer and device-specific controls need physical-device validation before production use.

## Trust and password encryption

The OS, app sandbox, Keystore, cryptographic provider, keyboard and installed binary are trusted. A compromised phone, malicious keyboard/accessibility service, camera or person using an unlocked vault can read secrets. Screenshot/overlay controls depend on Android and the manufacturer.

Copies of encrypted vaults allow offline guessing. Argon2id raises each guess's cost; a long unpredictable master password is still necessary. UI cooldowns do not constrain an attacker with a file. There is no password reset, remote recovery or server-held key.

| Offset | Bytes | Meaning |
| --- | --- | --- |
| 0 | 8 | ASCII `CAIRN001` envelope/KDF version |
| 8 | 16 | Random Argon2id salt |
| 24 | 12 | Random AES-GCM nonce |
| 36 | variable | Ciphertext followed by 16-byte tag |

The 36-byte header is AAD. Argon2id v1.3 uses 65,536 KiB, t=3, p=1, 32 output bytes. AES-256-GCM gets a fresh `SecureRandom` nonce every save. The salt remains stable until a master-password change, which derives a new key and salt. No separate password verifier is stored.

The original payload begins with a nonnegative 32-bit count. The expanded payload uses marker `-20261021`, then count. Values use big-endian integers and bounded strict UTF-8 strings. Original UUID/title/body/date/pin fields are followed by type, folder, tags, trash/password-change dates, field map, history and attachments. Unknown types, invalid/duplicate IDs, duplicate fields/attachments, invalid dates/lengths, malformed UTF-8, truncation and trailing data are rejected. Imports cannot choose KDF costs.

All item contents and metadata are encrypted together. File existence and ciphertext length are visible; files are not padded. Limits: 8 MiB encrypted file, 3,000 records, 64 fields/item, 10 revisions, 100 attachments/item (up to 16 GB each, stored outside the vault as described below). Fields allow 16,384 UTF-16 units, titles 240, bodies 262,144.

## Attached files

A file is encrypted under its own random 256-bit key and stored beside the vault in `files/<id>.bin`. The vault holds only its name, size and key, so files are never held whole in memory, the vault stays small, and changing the master password needs no re-encryption. Small attachments saved by older versions remain inside the vault.

The stored file is a 24-byte header (`CFILE001` and the file's UUID) followed by 1 MiB pieces sealed with AES-256-GCM. The nonce is seven zero bytes, the piece number (32-bit) and a last-piece flag; the header is associated data. A key encrypts exactly one file, so nonces never repeat. Pieces cannot be reordered, removed, cut short or moved to another file without failing authentication. The number and size of files are visible to someone with access to the storage; names, types and contents are not.

Previews are decrypted in memory. On Android a PDF is served to the system renderer through a proxy file descriptor, so nothing readable is written to storage. **Save a copy** writes a readable file after master-password verification. Files whose record is gone are deleted after the next unlock, which is what makes Undo possible until then.

A backup with files (`CAIRNBK1`) is the encrypted vault followed by the encrypted files as stored. Without files a backup is an ordinary vault file.

## Biometric route

Disabled by default. Enabling requires the master password again and a strong biometric cryptographic operation. Android 11+, Class 3 biometrics and a secure device lock are required.

A non-exportable Android Keystore AES-256 key wraps the derived 32-byte vault key. GCM/no padding, random IVs, `userAuthenticationRequired`, per-use zero-duration `AUTH_BIOMETRIC_STRONG`, biometric-enrolment invalidation and unlocked-device enforcement are configured. StrongBox is attempted first, with only a hardware-backed TEE fallback. KeyInfo must report supported hardware. Software storage and device-PIN fallback are refused.

The system `BiometricPrompt` carries a `CryptoObject`; the same authenticated cipher must complete `doFinal`. A success callback alone cannot release a key. The private 84-byte wrapper is `CBIO0001` (8), vault salt (16), IV (12), wrapped key/tag (48). The first 24 bytes are AAD. The salt binds it to the key generation. The master password is never stored.

Version 0.2.1 sends AAD and vault-key data only after the successful biometric callback. Keystore can cache an authentication error from an earlier AAD update and report it later at `doFinal`, even after a fingerprint is accepted. This fix changes operation timing, with the same authenticated header and wrapper format. Tests model the cached-error behavior, check readable enrollment and unlock, reject header tampering and mismatched crypto objects, and check cancellation/failed-scan handling. These tests do not replace validation on biometric hardware. See the [Android Keystore cipher implementation](https://android.googlesource.com/platform/frameworks/base.git/+/1406600d75c1a30ebdf45312b7fa0f4a4355194b/keystore/java/android/security/keystore2/AndroidKeyStoreCipherSpiBase.java).

Biometrics add an access route and extend trust to the biometric/Keystore implementation. Adding a biometric invalidates the device key. Failure falls back to the master-password gate. Password changes disable wrapping. Wrappers never enter backups/transfers and cannot unlock another phone. A recovered key must authenticate and parse the current vault before unlocking the UI. Backgrounding cancels authentication and invalidates late callbacks.

## Session, UI and persistence

The app locks on ordinary pause, screen-off, top-activity loss in multi-window mode or when idle (60 seconds by default, 30 seconds to 10 minutes in Settings). File work the person started, and the sync page while files are moving, count as activity. A file picker or the internal QR scanner launched by the unlocked vault receives a bounded 60-second session handoff. Pending non-password edits are saved, revealed fields masked and the background interface hidden before leaving. The one-minute timer and screen-off receiver remain active. Unrelated external activities cannot receive this exception. If the process dies or the handoff expires, results wait for another unlock. While an owned picker is open, Android does not reliably distinguish switching to another app from continuing in that picker; the session can remain in memory until the deadline or screen-off. Navigation history contains only destinations and search context, is never persisted, and is cleared on lock/destroy. Session epochs discard late password/biometric/import results. Owned key/password/plaintext/attachment arrays are overwritten where practical; model references and interface text are cleared. `String`, Android, `Editable`, `Cipher`, keyboard and GC can retain other copies. Complete RAM erasure is not promised. An already-running KDF may finish after lock, then its result is wiped.

The main navigation shell is absent from locked and autofill gates. Tab changes save valid non-password edits and mask revealed fields. Password input remains an in-memory draft until an explicit save; leaving the editor prompts for Save or Discard, and locking scrubs it. Password history and password-change dates advance only on deliberate saves or restores. Rotation preserves the unsaved password in memory while the unlocked editor is rebuilt. The Codes page intentionally displays current verification codes; the seed remains hidden, and navigation, handoffs and locking clear or mask the displayed values.

Secrets are excluded from saved state, logs, notifications, analytics and Android backups. Ciphertext is stored in private `noBackupFilesDir`. Inputs disable content capture/autofill where supported, implicit copy/cut/share and personalised keyboard learning. Explicit password-suite copy remains available.

AtomicFile writes, descriptor sync and committed-byte readback detect application write failures. Filesystem/power/device failures can still lose data. Failed saves during locking leave the last committed vault and can lose the final edits. Trash retains contents until permanent deletion. Deletion rewrites ciphertext; flash wear levelling, snapshots and previous backups can retain copies. No physical secure-erasure guarantee is made.

## Clipboard and exports

Note titles and bodies support native selection in the notebook. Item note text supports selection in the vault. Explicit clipboard copying has a first-copy warning, sensitive flag and 30-second in-process expiry. While Cairn is in front it clears only its own unchanged clip. Android hides the clipboard from background apps, so once you have switched away Cairn cannot check and clears whatever is there; something else copied within those 30 seconds is cleared too. The clip intentionally survives a vault lock briefly for pasting. Force-stop or process death can prevent clearing; other apps/keyboards can read it under Android's rules.

Plaintext CSV/attachment exports require master-password verification before the picker. They resume within a valid bounded handoff; an expired/locked session requires another unlock. No decrypted temporary file is written. Only the selected URI receives plaintext. An incomplete destination may remain after failure. Providers may have their own network connection. CSV excludes Trash/history/attachments; it is not a full backup. Literal CSV text can be interpreted as formulas by spreadsheet apps.

## Autofill

The exported service requires `BIND_AUTOFILL_SERVICE`; its authentication activity is private, launched through an immutable PendingIntent. The service holds no vault keys or credentials. Each request requires unlock and explicit login choice. App links use exact package plus installed single-signer SHA-256 certificate, checked before selection and before return. First binding requires confirmation. Different/rotated certificates cannot inherit the link. CSV cannot import trusted app bindings.

Parsing is bounded. Ambiguous password forms and new-password fields are never filled. When a form does not label its account field, the text box just before the password receives the username, never the password. Web fields must be scoped to a single HTTPS host reported by a browser with a pinned release certificate in passkey_browsers.json. This trusts the browser to supply accurate scheme and domain metadata. Android exposes no independent TLS verification here. Browser requests without host metadata fail closed for listed browsers. Cairn compares the exact host with saved HTTPS URLs and rejects userinfo and nondefault saved ports. The keyboard gets a generic unlock action with no credential values. The menu uses the same authenticated dataset. Unlock skips session grace, and the selected login is checked again before return. Card and address fill are not supported.

Saving: when Android reports that a sign-in, sign-up or change-password form is done, its own prompt asks whether to save to Cairn. Nothing reaches Cairn before that prompt is accepted. The service then reads the typed username and password from the form, under the same app and website identity checks as filling, and holds them in process memory for at most two minutes. The save screen collects them with a random single-use ticket. Only the ticket travels in an intent; the login itself never does. Saving needs an unlock and an explicit choice, and the identity checks run again before anything is stored. A repeated new password that does not match, or several different passwords, are refused rather than guessed. One-time codes and numeric PIN fields are never read. The captured login is dropped when the screen closes.

## Passkeys

See [provider design and release gates](PASSKEYS.md). A separate encrypted file holds software-based, portable ES256 passkeys. Cairn verifies the notebook master password on each request. The local store uses a distinct HMAC-SHA256 subkey derived from the notebook key. A master password change rotates linked local passkeys along with the notebook. Earlier independent stores need their original passphrase once to link. Portable backups retain the password used at export. Local copies and old backups remain valid until the relying party revokes a credential. Anyone who has a portable backup and its password can sign.

Android native requests require a direct HTTPS association check. This discloses a verification request to the site. Browser requests require a pinned privileged caller and an HTTPS RP match. Windows depends on a trusted package, the OS operation signature and a fresh user gesture. Keep this feature in preview until independent review and real device testing are complete.

## Imports, QR and authenticator

CSV parsing is bounded, supports RFC 4180 quoting and rejects duplicate headers/inconsistent columns. Unknown columns are hidden custom fields. Plaintext is read only after unlock, and merge requires confirmation. Encrypted files also require their original password and valid GCM tag. Existing UUIDs are skipped; aggregate save failure rolls back the in-memory list.

QR frames are `CAIRNQR1:<sha256>:<count>:<index>:<base64>`, maximum 128 frames of 600 ciphertext bytes. Bounds, mixed/conflicting frames and assembly hash are checked before AES-GCM authentication. The hash handles assembly errors and does not authorise decryption. Camera images stay in memory; only encrypted `scan.pending` is written temporarily.

Whole-vault copying preserves the original password. Item copies use an independent transfer password and fresh salt. No password/key is in a QR frame. There is no revocation, expiry, forward secrecy, continuous sync, conflict resolution or anti-rollback protection; old valid backups remain restorable.

TOTP follows RFC 6238 for SHA-1/256/512, 6 to 8 digits and periods of 5 to 600 seconds, plus Steam Guard codes, using the device clock. Setup QR codes are read in memory from the camera, a chosen picture or, on Windows, the screen; none of these images is stored. Scanned secrets pass between screens in memory, never through an Android intent. Login codes can be items of their own or belong to a login. Showing a setup QR code again needs the master password. Storing seeds with passwords puts both factors behind the same vault access. A separate authenticator keeps them separate. Password-health flags use local heuristics and make no breach or cracking-time claim.

## Device setup and local sync

A computer can listen for local connections while unlocked. Normal phone sync starts with paired devices. An explicit setup offer can also listen temporarily on Android. Devices pair by comparing a six-digit code derived from the Noise XX handshake hash and committed nonces. After pairing, a device accepts only the static keys it paired with. The sync identity key and per-device merge state live in `sync.cairn`, encrypted with the vault key, and never enter backups or transfers. Sockets open only to private, link-local, loopback, carrier-grade NAT and IPv6 unique-local addresses. Optional Bluetooth Classic uses system-paired devices and the same Noise identity. Setup transfers a sealed vault with a fresh recipient identity. See [SYNC.md](SYNC.md) for confirmation and revocation. Received records pass the vault's strict decoder and apply only to an unchanged vault version. Sync stops and its keys are wiped when the vault locks. A changed master password re-encrypts `sync.cairn`, so pairings survive. Paired devices are fully trusted with vault contents; remove retired devices. The phone now declares `INTERNET`, which Android requires for local sockets. Details and limits: [SYNC.md](SYNC.md).

## Desktop

The Windows/Linux app shares the vault format and cryptography (Rust: `argon2`, `aes-gcm`, `snow`). It locks on Windows session lock, optional minimise, idle timeout and explicit Lock, and drops the key and records on lock. On Windows its window is excluded from capture. The clipboard copy is kept out of clipboard history where supported and cleared after 30 seconds if unchanged. Files are written atomically with readback verification and owner-only permissions on Linux. The operating system, graphics stack, input methods and other programs running as the user remain trusted. See [desktop/README.md](desktop/README.md).

## Release

The completed preview has a retained development signing certificate, recorded in SIGNING.md. It differs from the original 0.1.0 and interrupted 0.2.0 previews. Those installations require a verified encrypted backup, fresh installation and restore. Keys/local settings are excluded from source. CI artifacts use disposable keys and cannot promise in-place updates. Use a controlled signing/update process and independent cryptographic/application review for production.

Implementation references:

- https://developer.android.com/identity/sign-in/biometric-auth
- https://developer.android.com/privacy-and-security/keystore
- https://developer.android.com/identity/autofill/autofill-services
- https://developer.android.com/reference/android/service/autofill/AutofillService
- https://www.rfc-editor.org/rfc/rfc9106.html
- https://www.rfc-editor.org/rfc/rfc6238.html (including verified erratum 2866)
