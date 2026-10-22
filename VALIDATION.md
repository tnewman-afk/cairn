# Validation for Cairn 0.2.0

Checked on 22 October 2026. These checks cover the completed source and the APK in `dist/`. The APK was built and tested in [GitHub Actions run 39758150059](https://github.com/tnewman-afk/cairn/actions/runs/39758150059), then signed locally with the retained development key. All 19 non-signature ZIP entries were compared by SHA-256 and remained identical to the verified CI APK. Earlier artifact hashes/signatures are superseded. This is not an independent security audit.

The final read-only workflow also [passed in run 39758676052](https://github.com/tnewman-afk/cairn/actions/runs/39758676052), including creation of an external CI keystore and building through the new `CAIRN_SIGNING_KEYSTORE` configuration. Artifact upload warnings in that run reflect the account storage quota, not test/build failures.

| Check | Result |
| --- | --- |
| Clean Gradle build | Passed |
| Automated tests | 83 passed, 0 failed, 0 errors |
| Android lint | 0 errors; 50 warnings |
| APK signature | APK Signature Schemes v2 and v3 verified; ZIP alignment verified |
| Package | app.cairn.notes, version 0.2.0 (2) |
| Android | Minimum API 26, target/compile 35 |
| Packaged internet permission | Absent |
| Packaged permissions | CAMERA, USE_BIOMETRIC, HIDE_OVERLAY_WINDOWS |
| Application debugging | Disabled; no debuggable/testOnly attributes |
| Autofill boundary | Private authentication activity; service requires BIND_AUTOFILL_SERVICE |
| Backups | allowBackup=false; cloud/device exclusions; noBackupFilesDir |
| Signing certificate | Retained local development certificate; cannot update either earlier preview in place |
| Rendered review | Notes/gate/editor/transfer, suite list/tools, masked card/login details and masked editor |

## Tests

| Suite | Passed | Failed/errors |
| --- | --- | --- |
| CsvVaultTest | 9 | 0 |
| DevicePolicyTest | 6 | 0 |
| NoteCodecTest | 8 | 0 |
| PasswordSuiteUiTest | 9 | 0 |
| PasswordToolsTest | 8 | 0 |
| QrTransferTest | 9 | 0 |
| SecurityLifecycleTest | 10 | 0 |
| TotpTest | 7 | 0 |
| VaultCryptoTest | 8 | 0 |
| VaultSuiteCodecTest | 9 | 0 |

Coverage includes encryption round trips and every-byte tampering, fresh nonces, wrong passwords, independent Argon2id output, original/expanded formats, malformed data and bounds, QR assembly plus authentication, attachment/history rules, CSV quoting/mapping/limits, generation, all 18 RFC 6238 vectors across SHA-1/256/512, biometric key policy, exact native autofill bindings, component exports, clipboard expiry/ownership, default Notes and animated switching, masked/re-hiding fields, single-line input mask preservation, save-before-lock, background/multi-window/idle locks, import authentication and confirmation, and master-password rotation with old-backup access.

The independent Argon2id vector uses UTF-8 password `correct horse battery staple`, salt bytes 00–0f, Argon2id v1.3, 65,536 KiB, t=3, p=1 and 32 output bytes. Python argon2-cffi and Bouncy Castle returned:

```
0d1a3c6523c8f06e4e0af9c515aa5b5448cfebd6838f2d52c3d8b6ef8ddc3c2e
```

Validation command, using JDK 17 and Android SDK 35:

```sh
./gradlew clean testDebugUnitTest lintDebug assembleDebug
```

UI tests use Robolectric API 35 with native graphics. Biometric tests inspect key configuration; they do not authorise a real hardware operation. Autofill tests cover policy/binding checks, not cross-app service behaviour on physical phones. Lint reports 43 English/text-concatenation findings, three annotation suggestions, one scanner-orientation finding, one legacy colour API finding, and two notices about the pinned Android Gradle Plugin and target API being older than current versions. No lint-error suppression or baseline is used. Gradle/Android deprecation warnings remain; Gradle is pinned to 8.13.

Exact cases, lint counts, packaged manifest and signature verification are in `validation/`.

## Artifact identity

APK SHA-256:

```
2560a22fc2cb7caa933c5d9868fe27fdc6617eead79db3e4a77a7130d06b8633
```

Development certificate SHA-256:

```
27ba03c6d0773d4ced6b038c576946c9b99d91749ecbb50ade7e692ad42637ec
```

The original 0.1.0 certificate was `d5d0fd4fe72ffade2257854ecbe95e9bc076da7d1613739396416b313f289e5f`; the interrupted 0.2.0 certificate was `b11c18375f8d116715a31efd79ea9fea3e922bb18a099370ad9b2a1a5e22415c`. See SIGNING.md for key history and follow README backup/fresh-install/restore instructions for either earlier installation.

The account's Actions artifact storage quota was full during delivery. The successful recovery run preserved the APK and reports through a temporary Git branch; its recovery write access was then removed from the permanent workflow. Future CI upload failures appear as warnings separately from test/build failures. The retained signed preview and compact validation records are checked into this branch.

## Remaining device checks

No physical phone or emulator was used. Test strong-biometric enrolment/unlock/cancellation, new enrolment invalidation and lockout; autofill in real apps, hostile forms, cancellation and certificate changes; camera QR transfer; SAF provider/lifecycle behaviour; screenshots/overlays, keyboard/accessibility and clipboard controls; process death, low storage and interrupted writes. Check across Android versions/manufacturers. Automated tests cannot replace these checks.

This is a development-signed preview. Independent application/cryptographic review and a controlled signing/update process remain necessary for production. Keep a tested encrypted backup rather than relying on this preview as the only copy of important credentials.
