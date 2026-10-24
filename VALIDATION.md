# Validation for Cairn 0.4.0

Checked on 24 October 2026. The APK was built and tested in [GitHub Actions](https://github.com/tnewman-afk/cairn/actions/runs/40109555342), then signed locally with the retained development key. All 19 non-signature APK entries remained identical by SHA-256 after signing.

| Check | Result |
| --- | --- |
| Clean build | Passed |
| Unit and lifecycle tests | 104 passed; no failures, errors or skips |
| Android 15 emulator | 46 assertions passed |
| Lint | 0 errors; 58 warnings |
| Signature and alignment | v2/v3 verified; ZIP alignment verified |
| Package | app.cairn.notes, version 0.4.0 (5) |
| SDK | Minimum 26; compile/target 35 |
| Internet permission | Absent |
| Debugging | Disabled; no debuggable/testOnly attributes |
| Update certificate | Same retained certificate as completed 0.2.0–0.3.0 |

## Test coverage

| Suite | Tests | Failures/errors |
| --- | --- | --- |
| BiometricUnlockTest | 5 | 0 |
| CsvVaultTest | 9 | 0 |
| DevicePolicyTest | 6 | 0 |
| NoteCodecTest | 8 | 0 |
| PasswordSuiteUiTest | 25 | 0 |
| PasswordToolsTest | 8 | 0 |
| QrTransferTest | 9 | 0 |
| SecurityLifecycleTest | 10 | 0 |
| TotpTest | 7 | 0 |
| VaultCryptoTest | 8 | 0 |
| VaultSuiteCodecTest | 9 | 0 |

The native-graphics UI tests cover persistent bottom navigation, wide-screen rail, saving edits when switching tabs, preserving the editor through width changes, returning to the last vault type within a session, masking revealed secrets, direct live codes, the generator page, startup preferences, Back history, imports and removal of navigation at lock. Existing encryption, codecs, QR, CSV, generators, TOTP, biometric policy/cipher ordering, clipboard, autofill binding and lifecycle cases still pass.

The real Android 15 AOSP x86_64 emulator uses a Pixel 7 Pro profile at 1080×2400 and 420 dpi. It checks all primary destinations, separate item types, native edge Back, editing and save-on-Back, real keyboard visibility and navigation restoration, live Codes, Generator as a page, Tools, the actual DocumentsUI picker and cancellation, startup preferences across activity restart, rotation between portrait bottom bar and landscape rail without locking, and ordinary background locking. Fixtures contain fake data and the harness refuses physical hardware. Production screenshot protection remains enabled; proof images draw the app's own decor. The keyboard itself is a separate system window and is not included in decor captures.

Phone, code, settings, generator, editor and wide/landscape layouts were inspected visually. The Code copy action was moved beside its value after this review. `UI_DESIGN.md` records the comparison and chosen layout. Exact assertions are in `validation/emulator-results.txt`; full XML, lint, emulator logs and screenshots are in the delivered validation archive.

Lint warnings concern text concatenation, API annotations, scanner orientation, a legacy colour API, a manifest compatibility attribute and pinned SDK/plugin versions. No baseline or new error suppression was added. Actions artifact storage was full; the reports were preserved through temporary development branches, then repository write access and recovery branches were removed.

## Artifact identity

APK SHA-256: `857d61a0e8dfaad372696c6dc417ff4ff881039ff93f54d37dbc5b6036566bc5`

Certificate SHA-256: `27ba03c6d0773d4ced6b038c576946c9b99d91749ecbb50ade7e692ad42637ec`

The private signing key remains outside Git. This is a development preview without an independent security audit. Physical Xiaomi biometric/Keystore behaviour, camera transfer and cross-app autofill still need phone testing. Provider-specific storage, low storage and interrupted-write checks remain device work. The existing screen-off, idle and bounded file-picker session policies are retained.
