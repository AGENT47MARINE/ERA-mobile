<#
  Pins model files in models.lock.json after M0 has chosen them: records each file's name, size and SHA-256.
  The app refuses any pushed model that isn't pinned here or whose hash differs.

  .\scripts\pin-models.ps1 -Id text -File "$env:LOCALAPPDATA\ERA-models\Qwen3.5-2B-Q4_0.gguf"
  Reel pipeline (all optional; ids are fixed):
  .\scripts\pin-models.ps1 -Id text_mmproj -File "$env:LOCALAPPDATA\ERA-models\mmproj-Qwen3.5-2B-F16.gguf"
  .\scripts\pin-models.ps1 -Id asr -File "$env:LOCALAPPDATA\ERA-models\Qwen3-ASR-0.6B-Q8_0.gguf"
  .\scripts\pin-models.ps1 -Id asr_mmproj -File "$env:LOCALAPPDATA\ERA-models\mmproj-Qwen3-ASR-0.6B-F16.gguf"
  .\scripts\pin-models.ps1 -Id lora_reel -File "$env:LOCALAPPDATA\ERA-models\era-reel-lora-F16.gguf"
#>
param([Parameter(Mandatory)] [string]$Id, [Parameter(Mandatory)] [string]$File)
$ErrorActionPreference = 'Stop'
$lockPath = Join-Path (Split-Path $PSScriptRoot -Parent) 'models.lock.json'
$lock = Get-Content $lockPath -Raw -Encoding UTF8 | ConvertFrom-Json
$f = Get-Item $File
$sha = (Get-FileHash $f.FullName -Algorithm SHA256).Hash.ToLower()
$entry = [pscustomobject]@{ id = $Id; file = $f.Name; bytes = $f.Length; sha256 = $sha }
$lock.models = @($lock.models | Where-Object { $_.id -ne $Id }) + $entry
# UTF-8 without a byte-order mark: the app's JSON parser reads the file as is
[IO.File]::WriteAllText($lockPath, ($lock | ConvertTo-Json -Depth 5), (New-Object Text.UTF8Encoding $false))
Write-Host "Pinned $Id = $($f.Name), $([math]::Round($f.Length / 1MB)) MB, sha256 $sha"
Write-Host "Copy the file to $env:LOCALAPPDATA\ERA-models\ so install.ps1 can push it."
