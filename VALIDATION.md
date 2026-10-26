# Validation for Cairn 0.5.0

Checked on 24 October 2026. [Build and test run](https://github.com/tnewman-afk/cairn/actions/runs/40113658517). The APK was signed locally with the retained development key. All 19 non-signature entries remain identical by SHA-256 to the CI-tested APK.

| Check | Result |
| --- | --- |
| Clean build | Passed |
| Unit/lifecycle tests | 111 passed, no failures/errors/skips |
| Android 15 emulator | 54 assertions passed |
| Lint | 0 errors, 56 warnings |
| Signature/alignment | v2/v3 verified, ZIP alignment verified |
| Package | app.cairn.notes, version 0.5.0 (6) |
| SDK | min 26, compile/target 35 |
| INTERNET permission | Absent |
| Debugging/test-only flags | Absent |
| Update certificate | Same as completed 0.2.0–0.4.0 |

| Test suite | Tests | Failures/errors |
| --- | --- | --- |
| BiometricUnlockTest | 5 | 0 |
| CsvVaultTest | 9 | 0 |
| DevicePolicyTest | 6 | 0 |
| NoteCodecTest | 8 | 0 |
| PasswordSuiteUiTest | 32 | 0 |
| PasswordToolsTest | 8 | 0 |
| QrTransferTest | 9 | 0 |
| SecurityLifecycleTest | 10 | 0 |
| TotpTest | 7 | 0 |
| VaultCryptoTest | 8 | 0 |
| VaultSuiteCodecTest | 9 | 0 |

The expanded UI tests check password typing pauses, explicit saves and idempotent repeated saves; encrypted storage on lock; Save/Discard/Keep editing on exit; unsaved password preservation on width changes; folder membership across passwords, cards and notes; counts, search and Back context; rename, duplicate rejection and deletion preserving items; moving items and folder inheritance on creation. Existing encryption, biometrics, codecs, clipboard, autofill, imports, navigation and lifecycle tests remain included.

The real Android 15 AOSP x86_64 emulator uses a Pixel 7 Pro profile at 1080×2400 and 420 dpi. It checks password saves and history, folder creation, mixed membership, counts and Back context, together with the existing keyboard, real edge Back, DocumentsUI picker cancellation, startup preference, portrait/landscape rail and ordinary background lock flows. The harness refuses physical hardware and contains fake fixtures. Proof images draw the app's decor; secure screenshot protection stays enabled and separate system windows such as the keyboard are not part of these images.

The folder home, contents and password-save layouts are inspected visually. Full test XML, lint, emulator logs and screenshots are retained in the validation archive. Actions storage was full; temporary report-delivery branches are removed after preserving the files, and the final workflow uses read-only repository permissions.

APK SHA-256: `736b93c06c8abad071a6a407297a11dd2a5663e234b5c119177f8b3395ce52f3`

Certificate SHA-256: `27ba03c6d0773d4ced6b038c576946c9b99d91749ecbb50ade7e692ad42637ec`

The private signing key stays outside Git and the source archive. This is a development preview without an independent security audit. Xiaomi fingerprint/Keystore hardware, camera transfer, cross-app autofill and provider-specific storage still require device validation. Existing history is retained; the correction controls future saves.
