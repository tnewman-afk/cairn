# Cairn 0.8.0-rc.1 local checks

Use an isolated checkout on Windows x64 with Rust stable and MSVC, a JDK compatible with Gradle 8.13, Android platform 35 and Build Tools 35.0.0. The release uses R8. The Android test APK uses the default local debug identity on this machine. Release signing requires a separate approved process.

```powershell
Push-Location desktop
cargo fmt --all -- --check
cargo build --locked -p cairn-core --examples
cargo test --workspace --locked
cargo clippy --locked -p cairn --tests --examples --no-deps -- -D warnings
cargo build --locked --release -p cairn
cargo run --locked --release -p cairn --example fixture
Pop-Location
.\gradlew.bat --console=plain --max-workers=4 testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest assembleRelease
```

Two more fixture modes render every screen of a made-up vault and pair with a phone or emulator. Debug builds only accept `CAIRN_TEST_LOOPBACK` and `CAIRN_TEST_USB`, which keep these checks off the real network.

```powershell
cargo run -p cairn-core --example demo -- target/demo
cargo run -p cairn --example fixture -- --demo ../../target/demo dark
$env:CAIRN_TEST_LOOPBACK = '1'; cargo run -p cairn --example fixture -- --sync 60
cargo run -p cairn --example fixture -- --screen
```

Start a test emulator with `-no-window`. An emulator window shares its clipboard with the computer, which replaces the clip under test and removes its sensitive flag.

The desktop fixture uses a temporary encrypted vault and disabled sync, and writes PPM frames under `desktop/target/fixture`. For an optional clipboard test on an **empty Windows test clipboard** run `cargo run --locked -p cairn --example clipboard_fixture` from desktop. The test deliberately copies synthetic text and waits 31 seconds for expiry. It refuses an occupied clipboard.

`HostAtomicFile` models Android's atomic rename-over-existing semantics for JVM fixtures. The Android application still uses the original `AtomicFile`, fsync and readback. The Rust examples enable Java/Rust interoperability tests. Check the XML results for skips.

## Disposable emulator only

Use a fresh Android 36 x86_64 AVD named `CairnFixture` with gesture navigation. Both test suites must run on this disposable emulator only. The first suite resets synthetic app records. Do not point these commands at a personal device or emulator. The launcher suite depends on the data left by the first suite. Run with the machine's normal debug signing configuration and no retained signing environment. Add the SDK platform-tools and build-tools/35.0.0 directories to PATH.

```powershell
$env:ANDROID_SERIAL = 'emulator-5580'
if ((adb emu avd name | Select-Object -First 1).Trim() -ne 'CairnFixture') { throw 'Wrong emulator' }
adb shell settings put secure show_ime_with_hard_keyboard 1
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -r app.cairn.notes.test/app.cairn.notes.EmulatorChecks
Copy-Item app/build/outputs/apk/release/app-release-unsigned.apk ../candidate-unsigned.apk
.\gradlew.bat -I validation/fixture-signing.gradle -PlauncherChecks assembleRelease assembleDebugAndroidTest
$apk = 'app/build/outputs/apk/release/app-release.apk'
python validation/verify_payload.py ../candidate-unsigned.apk $apk
apksigner.bat verify --verbose --print-certs $apk
zipalign.exe -c 4 $apk
aapt.exe dump badging $apk
aapt.exe dump permissions $apk
adb install -r $apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -r app.cairn.notes.test/app.cairn.notes.LauncherChecks
adb shell settings put system font_scale 1.5
Start-Sleep -Seconds 3
adb shell am instrument -w -r app.cairn.notes.test/app.cairn.notes.LauncherChecks
adb shell settings put system font_scale 1.0
```

To check autofill by hand, choose Cairn as the autofill service on the emulator and open the sample sign-in screen in the test package. It stands in for another app. Sign in, accept the save prompt, then sign in again with another password and check that Cairn offers an update.

```powershell
adb shell settings put secure autofill_service app.cairn.notes/.CairnAutofillService
adb shell am start -n app.cairn.notes.test/app.cairn.notes.SampleSignIn
adb shell am start -n app.cairn.notes.test/app.cairn.notes.SampleSignIn --ez signup true
```

For the optional small-phone and tablet checks, use the same disposable emulator at 440 dpi. Check the result after each run. Leave the fixture at its original display size and text scale.

```powershell
if ((adb emu avd name | Select-Object -First 1).Trim() -ne 'CairnFixture') { throw 'Wrong emulator' }
try {
    adb shell settings put system font_scale 1.5
    adb shell wm size 880x1760
    Start-Sleep -Seconds 3
    adb shell am instrument -w -r app.cairn.notes.test/app.cairn.notes.LauncherChecks
    adb shell settings put system font_scale 1.0
    adb shell wm size 2560x1800
    Start-Sleep -Seconds 3
    adb shell am instrument -w -r app.cairn.notes.test/app.cairn.notes.LauncherChecks
} finally {
    adb shell settings put system font_scale 1.0
    adb shell wm size reset
}
```

Require `status=passed` each time. On phones the launcher run checks opening and closing by swipe. With animations enabled it also checks for an intermediate frame with both horizontal translation and partial opacity. The init script applies only when explicitly supplied and produces a debug-signed test copy. Preserve the ordinary unsigned release separately. Run plain `assembleRelease` again to return to unsigned output. Use the existing [signing history](SIGNING.md) to check future update compatibility. Build outputs are `desktop/target/release/cairn.exe` and the APK paths above.

Before distribution repeat the checks on physical hardware, including strong biometrics, camera transfer, autofill, keyboard and screen reader use. Test a real Bluetooth Classic pair, loss of Wi-Fi, reconnection, unpairing and lock during transfer. Verify a signed upgrade and backup restore using disposable data. Review lint, platform targeting, code signing and security independently.
