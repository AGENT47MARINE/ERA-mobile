<#
  Build ERA and install it on the phone over USB (SYSTEM-DESIGN.md §7.3). No download links, no Play Store.

  .\scripts\install.ps1            release build (daily use; needs the keystore from new-keystore.ps1)
  .\scripts\install.ps1 -Debug     debug build (app.era.android.debug, test data only)
  .\scripts\install.ps1 -SkipBuild install the APK that is already built

  Models pinned in models.lock.json are pushed from %LOCALAPPDATA%\ERA-models\ when they are there; the app
  checks each file's SHA-256 at its next start and moves it inside the app.
#>
param([switch]$Debug, [switch]$SkipBuild)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
$adb = Join-Path $sdk 'platform-tools\adb.exe'
$zipalign = Get-ChildItem (Join-Path $sdk 'build-tools') -Directory | Sort-Object Name | Select-Object -Last 1 | ForEach-Object { Join-Path $_.FullName 'zipalign.exe' }
if (-not $env:JAVA_HOME -or -not (Test-Path "$env:JAVA_HOME\bin\java.exe") -or (& "$env:JAVA_HOME\bin\java.exe" -version 2>&1 | Out-String) -match 'version "2[5-9]') {
    $env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'   # the Android build rejects JDK 25+
}

$type = if ($Debug) { 'debug' } else { 'release' }
$appId = if ($Debug) { 'app.era.android.debug' } else { 'app.era.android' }
if (-not $SkipBuild) {
    Push-Location $root
    try { & .\gradlew.bat ("assemble" + (Get-Culture).TextInfo.ToTitleCase($type)) --console=plain; if ($LASTEXITCODE) { throw 'Build failed' } }
    finally { Pop-Location }
}
$apk = Get-ChildItem "$root\app\build\outputs\apk\$type" -Filter *.apk | Select-Object -First 1
if (-not $apk) { throw "No $type APK found" }
if ($apk.Name -like '*unsigned*') {
    throw "The release APK is unsigned. Create the release keystore once with .\scripts\new-keystore.ps1 (and back it up), or use -Debug."
}

& $zipalign -c -P 16 4 $apk.FullName | Out-Null
if ($LASTEXITCODE) { throw 'Native libraries are not 16 KB-aligned; Android 15/16 would run ERA in compatibility mode' }
Write-Host "16 KB alignment: OK ($([math]::Round($apk.Length / 1MB, 1)) MB)"

$devices = (& $adb devices) -match "`tdevice$"
if ($devices.Count -ne 1) { throw "Connect exactly one phone with USB debugging on (adb sees $($devices.Count))" }
& $adb install -r $apk.FullName
if ($LASTEXITCODE) { throw 'adb install failed (a signature mismatch needs an uninstall, which deletes ERA data: back it up first)' }

$lock = Get-Content "$root\models.lock.json" -Raw -Encoding UTF8 | ConvertFrom-Json
$cache = Join-Path $env:LOCALAPPDATA 'ERA-models'
$inbox = "/sdcard/Android/data/$appId/files/models/"
foreach ($m in $lock.models) {
    $f = Join-Path $cache $m.file
    if (-not (Test-Path $f)) { Write-Warning "Model $($m.id) not in $cache; features that need it will say so"; continue }
    & $adb shell mkdir -p $inbox | Out-Null
    & $adb push $f $inbox
}

Write-Host ""
Write-Host "Installed $appId. On the phone:"
Write-Host "  1. Open ERA. Set a screen lock and a fingerprint if asked."
Write-Host "  2. Read the notice, confirm 18+, and turn on only the purposes you want."
Write-Host "  3. Share a link from any app to 'Save to ERA' to test Saves."
Write-Host "  4. You -> Checks shows the database, full-text search, the ML process and any models pushed."
