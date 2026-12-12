$ErrorActionPreference = 'Stop'
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android/Sdk' }
$platform = Join-Path $sdk 'platforms/android-37/android.jar'
if (-not (Test-Path -LiteralPath $platform)) {
    $platform = Join-Path $sdk 'platforms/android-37/android-37.0/android.jar'
}
$tools = Join-Path $sdk 'build-tools/36.0.0'
if (-not (Test-Path -LiteralPath $platform) -or -not (Test-Path -LiteralPath "$tools/aapt2.exe")) {
    throw 'Install Android SDK API 37 and Build Tools 36.0.0, or set ANDROID_HOME.'
}

function Invoke-BuildTool($program, [string[]]$arguments) {
    & $program @arguments
    if ($LASTEXITCODE -ne 0) { throw "$program failed with exit code $LASTEXITCODE" }
}

$tempRoot = (Resolve-Path -LiteralPath ([IO.Path]::GetTempPath())).Path
$stage = Join-Path $tempRoot ('bt-pa-' + [guid]::NewGuid().ToString('N'))
Push-Location $PSScriptRoot
try {
    New-Item -ItemType Directory -Path "$stage/test", "$stage/classes", "$stage/dex", 'build' -Force | Out-Null
    $sources = @(Get-ChildItem 'app/src' -Recurse -Filter '*.java' | ForEach-Object FullName)
    Invoke-BuildTool javac @('-encoding', 'UTF-8', '-d', "$stage/test", 'app/src/jp/btpa/VoiceFilter.java', 'app/src/jp/btpa/VoiceGate.java', 'tests/VoiceFilterTest.java')
    Invoke-BuildTool java @('-cp', "$stage/test", 'jp.btpa.VoiceFilterTest')
    Invoke-BuildTool javac (@('-encoding', 'UTF-8', '--release', '11', '-classpath', $platform, '-d', "$stage/classes") + $sources)
    Invoke-BuildTool jar @('--create', '--file', "$stage/classes.jar", '-C', "$stage/classes", '.')
    Invoke-BuildTool "$tools/d8.bat" @('--min-api', '26', '--lib', $platform, '--output', "$stage/dex", "$stage/classes.jar")
    Invoke-BuildTool "$tools/aapt2.exe" @('compile', '--dir', 'app/res', '-o', "$stage/res.zip")
    Invoke-BuildTool "$tools/aapt2.exe" @('link', '-I', $platform, '--manifest', 'app/AndroidManifest.xml', '-o', "$stage/unsigned.apk", "$stage/res.zip")
    Invoke-BuildTool jar @('--update', '--file', "$stage/unsigned.apk", '-C', "$stage/dex", 'classes.dex')
    Invoke-BuildTool "$tools/zipalign.exe" @('-f', '4', "$stage/unsigned.apk", "$stage/aligned.apk")

    $keyDir = Join-Path $env:USERPROFILE '.android'
    $key = Join-Path $keyDir 'debug.keystore'
    if (-not (Test-Path -LiteralPath $key)) {
        New-Item -ItemType Directory -Path $keyDir -Force | Out-Null
        Invoke-BuildTool keytool @('-genkeypair', '-keystore', $key, '-storepass', 'android', '-keypass', 'android',
            '-alias', 'androiddebugkey', '-dname', 'CN=Android Debug,O=Android,C=US', '-keyalg', 'RSA', '-keysize', '2048', '-validity', '10000')
    }
    Invoke-BuildTool "$tools/apksigner.bat" @('sign', '--ks', $key, '--ks-pass', 'pass:android', '--ks-key-alias', 'androiddebugkey',
        '--key-pass', 'pass:android', '--v4-signing-enabled', 'false', '--out', "$stage/BT-PA.apk", "$stage/aligned.apk")
    Invoke-BuildTool "$tools/apksigner.bat" @('verify', '--verbose', "$stage/BT-PA.apk")
    Copy-Item -LiteralPath "$stage/BT-PA.apk" -Destination 'build/BT-PA.apk' -Force
    Write-Output "APK: $(Join-Path $PSScriptRoot 'build/BT-PA.apk')"
} finally {
    Pop-Location
    if (Test-Path -LiteralPath $stage) {
        $resolvedStage = (Resolve-Path -LiteralPath $stage).Path
        if ($resolvedStage -eq $stage -and (Split-Path -Parent $resolvedStage) -eq $tempRoot) {
            Remove-Item -LiteralPath $resolvedStage -Recurse -Force
        }
    }
}
