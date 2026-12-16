<#
.SYNOPSIS
  Runs the M0 model benchmarks on the USB-connected phone (PLAN.md §7, §15 M0).

  Speed: llama-bench (prompt 512 / generate 128 tokens, 4 and 6 threads) for each text model.
  Quality + latency: llama-server on the phone, reached over USB with `adb forward`, driven by eval.py
  with your own captions, frames and search items in scripts\m0\eval\.
  Peak RAM: VmHWM of llama-server after the eval.

  LEAN M0 (the phone has little free space): one model at a time is downloaded to the laptop cache,
  checked against the phone's free space, pushed, tested, then deleted from the phone AND the laptop.
  Peak use on the phone is the largest single tier-1 model: ~1.6 GB (MiniCPM-V 4.7-1B + projector).
  Tier 2 models run only with -Tier 2, i.e. when every tier-1 model of that kind failed.
  Results (small text files): ERA-Android\m0-results\<phone>\<model>\

.EXAMPLE
  .\phone-bench.ps1 -Stage space            # show the phone's free space and what each test needs
  .\phone-bench.ps1 -Stage install          # install the bench app over USB
  .\phone-bench.ps1 -Stage ocr              # push eval\ocr\*.png to the app for the OCR bench
  .\phone-bench.ps1 -Stage text             # tier-1 text models, one at a time
  .\phone-bench.ps1 -Stage vision -Only qwen3.5-0.8b
  .\phone-bench.ps1 -Stage text -Tier 2     # also Gemma-4-E2B (2.8 GB), only if tier 1 failed
  .\phone-bench.ps1 -Stage pull             # copy the app's results (device, OCR, a11y, battery, jobs, UPI)
  .\phone-bench.ps1 -Stage wallet           # M0c: vault filler (Qwen3.5-4B) on 64 synthetic documents, ~1-2 h, charging
  .\phone-bench.ps1 -Stage wallet -Docs 16  # a quicker first look on 16 of them
  .\phone-bench.ps1 -Stage tree             # M0c: embed a made-up 14-dot tree, then read it with the text model

  M0c stages run the DESKTOP's own wallet and tree code (ERA-MISC, or $env:ERA_DESKTOP) on the laptop, with the
  phone's llama-server as the model. Keep the phone plugged in: these are the overnight jobs of the real app.
#>
param(
    [Parameter(Mandatory)] [ValidateSet('space', 'install', 'ocr', 'text', 'vision', 'embedding', 'wallet', 'tree', 'pull')] [string]$Stage,
    [string[]]$Only = @(),
    [ValidateRange(1, 2)] [int]$Tier = 1,
    [int]$Threads = 4,
    [int]$Docs = 0,
    [switch]$KeepOnPhone,
    [switch]$KeepLocal
)
$ErrorActionPreference = 'Stop'
$root = Resolve-Path "$PSScriptRoot\..\.."
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$adb = Join-Path $sdk 'platform-tools\adb.exe'
$manifest = Get-Content "$PSScriptRoot\models.m0.json" -Raw | ConvertFrom-Json
$remote = '/data/local/tmp/era-m0'
$appData = '/sdcard/Android/data/app.era.m0/files/m0'

$cache = if ($env:ERA_M0_CACHE) { $env:ERA_M0_CACHE } else { "$env:LOCALAPPDATA\ERA-m0" }
$marginMb = 500   # keep at least this much free on the phone during a test

function Adb { & $adb @args; if ($LASTEXITCODE -ne 0) { throw "adb $args failed" } }
function Shell([string]$cmd) { & $adb shell $cmd }
function PhoneFreeMb {
    # toybox df -k: Filesystem 1K-blocks Used Available Use% Mounted-on
    $line = (Shell 'df -k /data/local/tmp') | Select-Object -Last 1
    [math]::Floor([double](($line -split '\s+')[3]) / 1024)
}
function NeedMb($m) { [int]$m.mb + [int]($m.mmproj_mb) }

$devices = (& $adb devices) -split "`n" | Where-Object { $_ -match "`tdevice" }
if ($devices.Count -ne 1) { throw "Connect exactly one phone over USB with USB debugging on (found $($devices.Count))." }
$phone = ((Shell 'getprop ro.product.model') -replace '\s', '_').Trim()
$results = Join-Path $root "m0-results\$phone"
New-Item -ItemType Directory -Force $results | Out-Null
Write-Host "Phone: $phone"

$free = PhoneFreeMb
Write-Host "Phone free space: $free MB"

switch ($Stage) {
    'space' {
        foreach ($kind in 'text', 'vision', 'embedding', 'wallet', 'tree') {
            foreach ($m in $manifest.$kind) {
                $need = (NeedMb $m) + $marginMb
                $fits = if ($need -le $free) { 'fits' } else { "needs $($need - $free) MB more" }
                Write-Host ("  tier {0}  {1,-9} {2,-20} {3,5} MB  {4}" -f $m.tier, $kind, $m.id, (NeedMb $m), $fits)
            }
        }
        Write-Host "  (+ ~23 MB for the bench app, ~22 MB for the llama.cpp binaries, $marginMb MB margin)"
        return
    }
    'install' {
        $apk = Join-Path $root 'm0-bench\app\build\outputs\apk\debug\app-debug.apk'
        if (-not (Test-Path $apk)) { throw "Build the app first: m0-bench\gradlew.bat assembleDebug" }
        Adb install -r $apk
        Write-Host 'Installed. Open "ERA M0 bench" on the phone and tap 1 · Device probe.'
        return
    }
    'ocr' {
        Shell "mkdir -p $appData/ocr" | Out-Null
        $imgs = Get-ChildItem "$PSScriptRoot\eval\ocr" -File | Where-Object Extension -in '.png', '.jpg', '.jpeg', '.webp'
        if (-not $imgs) { throw 'Put your screenshots in scripts\m0\eval\ocr\ first.' }
        foreach ($i in $imgs) { Adb push $i.FullName "$appData/ocr/$($i.Name)" | Out-Null }
        Write-Host "Pushed $($imgs.Count) screenshots. In the app, tap 2 · OCR bench, then run -Stage pull."
        return
    }
    'pull' {
        Adb pull "$appData/." (Join-Path $results 'app') | Out-Null
        Write-Host "Copied to $results\app"
        if (Test-Path "$results\app\ocr_out") {
            python "$PSScriptRoot\eval.py" ocr-score --ocr-out "$results\app\ocr_out" --truth "$PSScriptRoot\eval\ocr"
        }
        return
    }
}

# ---- model stages ----------------------------------------------------------------------------
$bin = Join-Path $cache 'llama-android\bin'
if (-not (Test-Path "$bin\llama-server")) { throw 'Build the binaries first: .\build-llama-android.ps1' }
Shell "mkdir -p $remote/bin $remote/models" | Out-Null
# Leftovers from an interrupted run would eat the phone's space: clear them first
Shell "rm -f $remote/models/*" | Out-Null
foreach ($b in 'llama-bench', 'llama-server') { Adb push "$bin\$b" "$remote/bin/$b" | Out-Null }
Shell "chmod 755 $remote/bin/*" | Out-Null

function Push-Model($m) {
    $need = (NeedMb $m) + $marginMb
    $free = PhoneFreeMb
    if ($free -lt $need) {
        throw "Not enough space on the phone for $($m.id): needs $need MB (incl. $marginMb MB margin), has $free MB. Free some space and re-run with -Only $($m.id)."
    }
    & "$PSScriptRoot\fetch-models.ps1" -Only $m.id
    $dir = Join-Path $cache "models\$($m.id)"
    Write-Host "push  $($m.id) ($(NeedMb $m) MB; phone has $free MB free) ..."
    Adb push (Join-Path $dir $m.file) "$remote/models/$($m.file)" | Out-Null
    if ($m.mmproj) { Adb push (Join-Path $dir $m.mmproj) "$remote/models/$($m.mmproj)" | Out-Null }
}
function Remove-Model($m) {
    if (-not $KeepOnPhone) { Shell "rm -f $remote/models/*" | Out-Null }
    if (-not $KeepLocal) { Remove-Item -Recurse -Force (Join-Path $cache "models\$($m.id)") -ErrorAction SilentlyContinue }
}
function Start-Server($m, [string]$extra, [int]$ctx = 4096) {
    Shell "pkill -f llama-server" | Out-Null
    $mm = if ($m.mmproj) { "--mmproj $remote/models/$($m.mmproj)" } else { '' }
    Shell "cd $remote && nohup ./bin/llama-server -m models/$($m.file) $mm -t $Threads -c $ctx --host 127.0.0.1 --port 8090 $extra > server.log 2>&1 &" | Out-Null
    Adb forward tcp:8090 tcp:8090 | Out-Null
    for ($i = 0; $i -lt 120; $i++) {
        try { if ((Invoke-WebRequest http://127.0.0.1:8090/health -UseBasicParsing -TimeoutSec 2).StatusCode -eq 200) { return } } catch {}
        Start-Sleep -Seconds 1
    }
    Shell "cat $remote/server.log | tail -n 30"
    throw "llama-server did not come up for $($m.id)"
}
function Stop-Server($outDir) {
    $peak = Shell "pid=`$(pidof llama-server); grep VmHWM /proc/`$pid/status"
    "$peak".Trim() | Set-Content (Join-Path $outDir 'peak_ram.txt')
    Write-Host "  peak RAM: $peak"
    Adb pull "$remote/server.log" (Join-Path $outDir 'server.log') | Out-Null
    Shell "pkill -f llama-server" | Out-Null
}

$thermal = { Shell 'cat /sys/class/thermal/thermal_zone0/temp' }
function Py { python @args; if ($LASTEXITCODE -ne 0) { throw "python $($args[0]) $($args[1]) failed" } }
$m0c = Join-Path $PSScriptRoot 'm0c.py'
$treeCorpus = Join-Path $PSScriptRoot 'eval\tree\corpus.json'
$treeVectors = Join-Path $results 'tree-vectors'

if ($Stage -in 'wallet', 'tree') {
    $bat = Shell 'dumpsys battery'
    if (-not ($bat -match 'AC powered: true|USB powered: true|Wireless powered: true')) {
        Write-Warning 'The phone is not charging. M0c measures the overnight jobs: plug it in (a wall charger is best) for comparable results.'
    }
    Write-Host ("Battery: " + (($bat | Select-String 'level:|temperature:') -join ', ').Trim())
}
if ($Stage -eq 'tree' -and -not (Test-Path "$treeVectors\vectors.json")) {
    # One model at a time: embed the made-up tree first, delete the embedding model, then load the text model
    $e = $manifest.embedding | Where-Object id -eq $manifest.tree_embedding | Select-Object -First 1
    New-Item -ItemType Directory -Force $treeVectors | Out-Null
    Push-Model $e
    try {
        Start-Server $e '--embedding'
        Py $m0c tree-embed --out $treeVectors --corpus $treeCorpus
        Stop-Server $treeVectors
    } finally {
        Remove-Model $e
        Shell "pkill -f llama-server" | Out-Null
    }
}
foreach ($m in $manifest.$Stage) {
    if ($Only.Count) { if ($Only -notcontains $m.id) { continue } }
    elseif ($m.tier -gt $Tier) { continue }
    # M0c results get their own folder: the same model id can also have text-stage results
    $out = if ($Stage -in 'wallet', 'tree') { Join-Path $results "$Stage-$($m.id)" } else { Join-Path $results $m.id }
    New-Item -ItemType Directory -Force $out | Out-Null
    Push-Model $m
    try {
        switch ($Stage) {
            'text' {
                Write-Host "  llama-bench (threads 4 and 6, 3 repeats) ..."
                Shell "cd $remote && ./bin/llama-bench -m models/$($m.file) -p 512 -n 128 -t 4,6 -r 3 -o json" |
                    Set-Content (Join-Path $out 'llama-bench.json') -Encoding utf8
                Start-Server $m ''
                python "$PSScriptRoot\eval.py" text --model $m.id --out $out --captions "$PSScriptRoot\eval\captions.tsv"
                Stop-Server $out
            }
            'vision' {
                Start-Server $m ''
                python "$PSScriptRoot\eval.py" vision --model $m.id --out $out --frames "$PSScriptRoot\eval\frames"
                Stop-Server $out
            }
            'embedding' {
                Start-Server $m '--embedding'
                python "$PSScriptRoot\eval.py" embed --model $m.id --out $out --items "$PSScriptRoot\eval\items.tsv" --queries "$PSScriptRoot\eval\queries.tsv"
                Stop-Server $out
            }
            'wallet' {
                Start-Server $m '-np 1' 8192
                $lim = if ($Docs -gt 0) { @('--limit', $Docs) } else { @() }
                Py $m0c wallet --model $m.id --out $out @lim
                Stop-Server $out
            }
            'tree' {
                Start-Server $m '-np 1' 8192
                Py $m0c tree-read --model $m.id --out $out --vectors "$treeVectors\vectors.json" --corpus $treeCorpus
                Stop-Server $out
            }
        }
        "thermal_zone0 after: $(& $thermal)" | Add-Content (Join-Path $out 'peak_ram.txt')
    } finally {
        Remove-Model $m
        Shell "pkill -f llama-server" | Out-Null
    }
    Write-Host "  results in $out"
    Start-Sleep -Seconds 60   # let the phone cool between models so results stay comparable
}
