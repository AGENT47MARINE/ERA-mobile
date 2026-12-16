<#
  Put an ERA backup on the phone over USB, ready to restore (PLAN.md R7.3). Then on the phone: during setup tap
  "Restore from a backup" (or You -> Backup -> Restore from a backup), pick the file in Download/ERA and type its
  passphrase. Restoring replaces everything in ERA on that phone.

  .\scripts\restore.ps1                                   the newest file in %USERPROFILE%\ERA-backups
  .\scripts\restore.ps1 -File D:\safe\era-backup-20261213-1405.erab
#>
param([string]$File)
$ErrorActionPreference = 'Stop'
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
$adb = Join-Path $sdk 'platform-tools\adb.exe'
$phoneDir = '/sdcard/Download/ERA'

if (-not $File) {
    $newest = Get-ChildItem (Join-Path $env:USERPROFILE 'ERA-backups') -Filter 'era-backup-*.erab' -ErrorAction SilentlyContinue | Sort-Object Name | Select-Object -Last 1
    if (-not $newest) { throw "No backups in $env:USERPROFILE\ERA-backups. Pass -File <path>." }
    $File = $newest.FullName
}
if (-not (Test-Path $File)) { throw "$File not found" }
$head = [System.IO.File]::ReadAllBytes($File)[0..3]
if ([System.Text.Encoding]::ASCII.GetString($head) -ne 'ERAB') { throw "$File isn't an ERA backup" }

$devices = (& $adb devices) -match "`tdevice$"
if ($devices.Count -ne 1) { throw "Connect exactly one phone with USB debugging on (adb sees $($devices.Count))" }
$name = Split-Path $File -Leaf
& $adb shell "mkdir -p $phoneDir" | Out-Null
& $adb push $File "$phoneDir/$name" | Out-Null
if ($LASTEXITCODE) { throw "Couldn't copy $name to the phone" }
$phoneHash = ((& $adb shell "sha256sum '$phoneDir/$name'") -split '\s+')[0].ToLower()
if ($phoneHash -ne (Get-FileHash -Algorithm SHA256 $File).Hash.ToLower()) { throw "$name changed on the way. Try again." }
# let the system file picker see the new file at once
& $adb shell "am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d 'file://$phoneDir/$name'" | Out-Null
Write-Host "On the phone: Download/ERA/$name. In ERA tap 'Restore from a backup', pick it, and type its passphrase."
Write-Host "After restoring, delete the file from the phone's Download/ERA folder."
