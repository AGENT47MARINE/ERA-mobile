<#
  Run every test (PLAN.md R7.4): the desktop unit tests, then the on-device tests on the Android emulator, with
  the debug build only. Test data only: never point this at a phone that holds your real ERA data.

  .\scripts\test-emulator.ps1                      starts the emulator if needed, then runs everything
  .\scripts\test-emulator.ps1 -Avd My_Avd          another emulator (it needs an image with arm64 translation)
  .\scripts\test-emulator.ps1 -UnitOnly            only the desktop unit tests

  The emulator needs a screen lock for the vault; this script sets PIN 1234 on an emulator that has none.
#>
param([string]$Avd = 'Medium_Phone_API_36.1', [switch]$UnitOnly)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
$adb = Join-Path $sdk 'platform-tools\adb.exe'
$emulator = Join-Path $sdk 'emulator\emulator.exe'
if (-not $env:JAVA_HOME -or -not (Test-Path "$env:JAVA_HOME\bin\java.exe") -or (& "$env:JAVA_HOME\bin\java.exe" -version 2>&1 | Out-String) -match 'version "2[5-9]') {
    $env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'   # the Android build rejects JDK 25+
}

Push-Location $root
try {
    & .\gradlew.bat test --console=plain
    if ($LASTEXITCODE) { throw 'Unit tests failed: see the report under each module''s build\reports\tests' }
    if ($UnitOnly) { return }

    # only emulators: on-device tests must never run against a real phone's ERA
    $serial = (& $adb devices) | Where-Object { $_ -match "^(emulator-\d+)\s+device$" } | ForEach-Object { $Matches[1] } | Select-Object -First 1
    if (-not $serial) {
        Write-Host "Starting the emulator $Avd ..."
        Start-Process $emulator -ArgumentList @('-avd', $Avd, '-no-snapshot-save') -WindowStyle Minimized
        $deadline = (Get-Date).AddMinutes(4)
        do {
            Start-Sleep -Seconds 5
            $serial = (& $adb devices) | Where-Object { $_ -match "^(emulator-\d+)\s+device$" } | ForEach-Object { $Matches[1] } | Select-Object -First 1
            $booted = if ($serial) { (& $adb -s $serial shell getprop sys.boot_completed 2>$null) -match '1' } else { $false }
        } until ($booted -or (Get-Date) -gt $deadline)
        if (-not $booted) { throw "The emulator didn't finish starting in 4 minutes" }
    }
    $env:ANDROID_SERIAL = $serial
    $locked = (& $adb -s $serial shell locksettings get-disabled 2>$null) -match 'false'
    $hasPin = (& $adb -s $serial shell "locksettings verify --old 1234" 2>$null) -match 'verified'
    if (-not $hasPin -and -not $locked) { & $adb -s $serial shell locksettings set-pin 1234 | Out-Null; Write-Host 'Set emulator PIN 1234' }

    & .\gradlew.bat :app:connectedDebugAndroidTest --console=plain
    $code = $LASTEXITCODE
    $xml = Get-ChildItem "$root\app\build\outputs\androidTest-results\connected" -Recurse -Filter *.xml -ErrorAction SilentlyContinue
    foreach ($f in $xml) {
        [xml]$r = Get-Content $f.FullName
        $s = $r.testsuite
        Write-Host ("{0}: {1} tests, {2} failed, {3} skipped" -f $s.name, $s.tests, $s.failures, $s.skipped)
    }
    if ($code) { throw 'On-device tests failed: app\build\reports\androidTests\connected\index.html' }
    Write-Host 'All tests passed.'
} finally { Pop-Location }
