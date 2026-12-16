<#
.SYNOPSIS
  Downloads M0 candidate models from Hugging Face into the local cache (outside OneDrive):
  $env:ERA_M0_CACHE, default %LOCALAPPDATA%\ERA-m0\models. Records SHA-256 in models.m0.lock.json;
  a model downloaded again later is checked against it.
  Normally called by phone-bench.ps1 for one model at a time (lean M0); you rarely run it by hand.
.EXAMPLE
  .\fetch-models.ps1 -Only lfm2.5-1.2b
#>
param(
    [Parameter(Mandatory)] [string[]]$Only
)
$ErrorActionPreference = 'Stop'
$cache = if ($env:ERA_M0_CACHE) { $env:ERA_M0_CACHE } else { "$env:LOCALAPPDATA\ERA-m0" }
$manifest = Get-Content "$PSScriptRoot\models.m0.json" -Raw | ConvertFrom-Json
$lockPath = "$PSScriptRoot\models.m0.lock.json"
$lock = [ordered]@{}
if (Test-Path $lockPath) { (Get-Content $lockPath -Raw | ConvertFrom-Json).PSObject.Properties | ForEach-Object { $lock[$_.Name] = $_.Value } }

$all = @($manifest.text) + @($manifest.vision) + @($manifest.embedding) + @($manifest.wallet) + @($manifest.tree)
foreach ($id in $Only) {
    # An id can be listed under several stages (same file); the first entry is used
    $m = $all | Where-Object id -eq $id | Select-Object -First 1
    if (-not $m) { throw "Unknown model id: $id" }
    $files = @(@{ name = $m.file; mb = $m.mb })
    if ($m.mmproj) { $files += @{ name = $m.mmproj; mb = $m.mmproj_mb } }
    $dir = Join-Path $cache "models\$id"
    New-Item -ItemType Directory -Force $dir | Out-Null
    foreach ($f in $files) {
        $path = Join-Path $dir $f.name
        $key = "$id/$($f.name)"
        $url = "https://huggingface.co/$($m.repo)/resolve/main/$($f.name)"
        if (-not (Test-Path $path)) {
            Write-Host "get   $key  (~$($f.mb) MB)"
            & curl.exe -L --fail --retry 3 -C - -o "$path.part" $url
            if ($LASTEXITCODE -ne 0) { throw "download failed: $url" }
            Move-Item "$path.part" $path -Force
        }
        $sha = (Get-FileHash $path -Algorithm SHA256).Hash.ToLower()
        if ($lock[$key] -and $lock[$key].sha256 -ne $sha) {
            Remove-Item $path -Force
            throw "Checksum mismatch for $key (expected $($lock[$key].sha256)). File deleted; try again."
        }
        $lock[$key] = [ordered]@{ sha256 = $sha; bytes = (Get-Item $path).Length; url = $url }
    }
}
$lock | ConvertTo-Json -Depth 4 | Set-Content $lockPath -Encoding utf8
