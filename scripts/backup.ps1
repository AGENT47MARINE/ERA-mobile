<#
  Copy ERA backups off the phone over USB (PLAN.md R7.3, SYSTEM-DESIGN.md §4.4.1). Make the backup on the phone
  first: You -> Backup -> Back up now. The file is already encrypted with your backup passphrase.

  .\scripts\backup.ps1                       copies every era-backup-*.erab to %USERPROFILE%\ERA-backups
  .\scripts\backup.ps1 -To D:\safe           another folder (an external drive is a good second copy)
  .\scripts\backup.ps1 -Keep                 leave the files on the phone too

  Each file is checked with SHA-256 on both sides before the phone's copy is deleted.
#>
param([string]$To = (Join-Path $env:USERPROFILE 'ERA-backups'), [switch]$Keep)
$ErrorActionPreference = 'Stop'
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
$adb = Join-Path $sdk 'platform-tools\adb.exe'
$phoneDir = '/sdcard/Download/ERA'

$devices = (& $adb devices) -match "`tdevice$"
if ($devices.Count -ne 1) { throw "Connect exactly one phone with USB debugging on (adb sees $($devices.Count))" }
New-Item -ItemType Directory -Force $To | Out-Null

$files = @(& $adb shell "ls $phoneDir/era-backup-*.erab 2>/dev/null" | Where-Object { $_ -match '\.erab\s*$' } | ForEach-Object { $_.Trim() })
if ($files.Count -eq 0) { Write-Host "No backups on the phone. Make one first: ERA -> You -> Backup -> Back up now."; exit 0 }

foreach ($f in $files) {
    $name = Split-Path $f -Leaf
    $dest = Join-Path $To $name
    Write-Host "Copying $name ..."
    & $adb pull $f $dest | Out-Null
    if ($LASTEXITCODE) { throw "Couldn't copy $name" }
    $phoneHash = ((& $adb shell "sha256sum '$f'") -split '\s+')[0].ToLower()
    $laptopHash = (Get-FileHash -Algorithm SHA256 $dest).Hash.ToLower()
    if ($phoneHash -ne $laptopHash) { Remove-Item $dest -Force; throw "$name changed on the way: the copy was deleted and the phone's file kept. Try again." }
    $mb = [math]::Round((Get-Item $dest).Length / 1MB, 1)
    if ($Keep) { Write-Host "  saved $dest ($mb MB), checked; the phone keeps its copy" }
    else {
        & $adb shell "rm '$f'" | Out-Null
        Write-Host "  saved $dest ($mb MB), checked; removed from the phone"
    }
}
Write-Host "Keep these files and your backup passphrase apart: the passphrase is the only way to open them."
