# ERA's true battery share (R9.11). Android does not let an app read its own battery use, so this reads it over USB.
# Usage: .\scripts\battery.ps1 -Reset    (before a day of normal use, phone unplugged afterwards)
#        .\scripts\battery.ps1           (after: prints ERA's estimated mAh and its share of the total)
param([switch]$Reset, [string]$Package = "app.era.android")
$ErrorActionPreference = "Stop"
if (-not (Get-Command adb -ErrorAction SilentlyContinue)) { throw "adb not found: install Android platform-tools and connect the phone by USB." }
if ($Reset) {
    adb shell dumpsys batterystats --reset | Out-Null
    Write-Output "Battery stats reset. Unplug the phone, use it normally, then run this script again without -Reset."
    exit 0
}
$uid = (adb shell cmd package list packages -U $Package) -replace '.*uid:', '' | Select-Object -First 1
if (-not $uid) { throw "$Package is not installed on the connected phone." }
$u = "u0a" + ([int]$uid - 10000)
$stats = adb shell dumpsys batterystats --charged
$total = ($stats | Select-String -Pattern 'Computed drain: ([\d.]+)' | Select-Object -First 1).Matches.Groups[1].Value
$mine = ($stats | Select-String -Pattern ("UID " + $u + ": ([\d.]+)") | Select-Object -First 1).Matches.Groups[1].Value
if (-not $total -or -not $mine) { Write-Output "Couldn't find ERA ($u) in the battery stats yet. Use the phone unplugged for a while and try again."; exit 1 }
$share = [math]::Round(100 * [double]$mine / [double]$total, 2)
Write-Output "ERA used $mine mAh of $total mAh since the reset: $share %."
