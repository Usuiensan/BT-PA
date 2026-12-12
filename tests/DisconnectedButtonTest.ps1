$ErrorActionPreference = 'Stop'
$emulator = 'emulator-5554'
adb -s $emulator install -r -g "$PSScriptRoot/../build/BT-PA.apk"
if ($LASTEXITCODE) { throw 'Could not install the APK on the test emulator.' }
adb -s $emulator shell wm dismiss-keyguard
adb -s $emulator shell am start -W -S -n jp.btpa/.MainActivity
if ($LASTEXITCODE) { throw 'Could not start BT-PA.' }

$focus = adb -s $emulator shell dumpsys window | Select-String 'mCurrentFocus'
if ($focus -notmatch 'jp\.btpa/') { throw "BT-PA is not in the foreground: $focus" }
$display = adb -s $emulator shell wm size | Select-Object -Last 1
if ($display -notmatch '(\d+)x(\d+)') { throw 'Could not read the emulator display size.' }
adb -s $emulator shell input tap ([int]([int]$Matches[1] / 2)) ([int]([int]$Matches[2] / 2))

for ($attempt = 0; $attempt -lt 20; $attempt++) {
    $focus = adb -s $emulator shell dumpsys window | Select-String 'mFocusedApp'
    if ($focus -match 'com\.android\.settings/') {
        Write-Output 'The disconnected speaker button opened Android Settings.'
        adb -s $emulator shell input keyevent BACK
        exit 0
    }
    Start-Sleep -Milliseconds 250
}
throw "The disconnected speaker button should open Android Settings. Focused window: $focus"
