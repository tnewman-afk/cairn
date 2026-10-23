# Validation for Cairn 0.3.0

Checked on 23 October 2026 against the source and APK in this branch. Built and tested in [GitHub Actions](https://github.com/tnewman-afk/cairn/actions/runs/39930111271), then signed locally with the retained development key. All 19 non-signature APK entries remained identical by SHA-256 after signing.

| Check | Result |
| --- | --- |
| Clean Gradle build | Passed |
| Unit/lifecycle tests | 96.0 passed; no failures, errors or skips |
| Android 15 emulator | 34 user-flow assertions passed |
| Android lint | 0 errors; 54 warnings |
| Signature | v2 and v3 verified; ZIP alignment verified |
| Package | app.cairn.notes, version 0.3.0 (4) |
| Android | Minimum API 26, compile/target API 35 |
| Internet permission | Absent |
| Debugging | Disabled; no debuggable/testOnly attributes |
| Update identity | Same certificate as completed 0.2.0 and 0.2.1 |

## Automated coverage

| Suite | Tests | Failures/errors |
| --- | --- | --- |
| BiometricUnlockTest | 5 | 0 |
| CsvVaultTest | 9 | 0 |
| DevicePolicyTest | 6 | 0 |
| NoteCodecTest | 8 | 0 |
| PasswordSuiteUiTest | 17 | 0 |
| PasswordToolsTest | 8 | 0 |
| QrTransferTest | 9 | 0 |
| SecurityLifecycleTest | 10 | 0 |
| TotpTest | 7 | 0 |
| VaultCryptoTest | 8 | 0 |
| VaultSuiteCodecTest | 9 | 0 |

Tests cover encryption and malformed input, codec limits, CSV parsing/confirmation, QR assembly, password generation/history, RFC 6238 TOTP vectors, biometric cipher ordering and key policy, autofill bindings, clipboard expiry, save/lock behavior and password rotation. Navigation checks cover dedicated sections, nested Back routes, immediate Hide and automatic masking, persistent startup preferences, picker cancellation and selected encrypted files, timeout, screen-off and rejection of unrelated activity handoffs.

The emulator uses Android 15 AOSP x86_64 with a Pixel 7 Pro profile, 1080×2400 and 420 dpi, with gesture navigation. It installs the real APK and a separate instrumentation package. Fake encrypted fixtures are seeded only after an emulator hardware check. It checks section isolation, saving on Back, the actual edge Back gesture, Show/Hide and 15-second masking, category/tool routes, a real DocumentsUI picker and cancellation, preference changes across lock and activity restart, and locking on ordinary Home/backgrounding. Production screenshot protection remains enabled; screenshots are rendered from the app's own decor with fake data and were inspected visually. The test source is in `app/src/androidTest/`, and `validation/emulator-results.txt` lists each assertion.

Lint warnings remain for English/text concatenation, API annotations, scanner orientation, a legacy colour API and pinned SDK/plugin versions. No lint baseline or error suppression was added. The compact counts and exact test cases are in `validation/`; full reports and emulator screenshots are in the delivered validation archive.

## Artifact identity

APK SHA-256: `dcca2106894e0f7e895b299bef9fd9c60af76862c106d8d4db4586eabceaa7fa`

Development certificate SHA-256: `27ba03c6d0773d4ced6b038c576946c9b99d91749ecbb50ade7e692ad42637ec`

The private signing key remains outside Git. See SIGNING.md for update identity and earlier previews. Actions artifact storage was full, so delivery files were recovered through temporary development branches. The permanent workflow has read-only repository permission and normal report uploads; upload failures are reported separately from validation failures.

## Limits of verification

This is a development preview without an independent security audit. The emulator does not validate Xiaomi fingerprint/Keystore hardware, manufacturer rendering or physical camera transfer. Retest biometric enrollment/unlock on the Xiaomi after updating. Physical autofill, provider-specific file operations, clipboard/keyboard/accessibility behavior, process death, low storage and interrupted writes still need device testing. The picker handoff is bounded to one minute; screen-off still locks. Ordinary app backgrounding still locks immediately.
