# From the checkout root, after installing debug and debugAndroidTest on CairnFixture.
$ErrorActionPreference="Stop"
$serial="emulator-5580"
if ((adb -s $serial emu avd name | Select-Object -First 1).Trim() -ne "CairnFixture"){throw "Expected disposable CairnFixture"}
$remote="/sdcard/Android/data/app.cairn.notes/files/ui-checks"
$local="desktop/target/passkey-fixture"
New-Item -ItemType Directory -Force $local | Out-Null
function Test-CairnPasskeyStage($stage) {
  $result=adb -s $serial shell am instrument -w -r -e passkeys $stage app.cairn.notes.test/app.cairn.notes.EmulatorChecks
  $result
  if (($result -join " ") -notmatch "status=passed") {throw "$stage failed"}
}
Test-CairnPasskeyStage "export"
adb -s $serial pull "$remote/android.cairnkeys" "$local/android.cairnkeys"
if($LASTEXITCODE){throw "No fixture"}
cargo test --manifest-path desktop/Cargo.toml --locked -p cairn --bin cairn ctap::tests::android_interop -- --ignored --exact
if($LASTEXITCODE){throw "Windows failed"}
foreach($item in "win.auth","win.sig","windows.spki","windows.cairnkeys"){
  adb -s $serial push "$local/$item" "$remote/$item"
  if($LASTEXITCODE){throw "Transfer failed"}
}
Test-CairnPasskeyStage "verify"
