<#
  Rebuilds docs\ERA-Android-Overview.docx from build.js (text) and diagrams.py (figures),
  then opens it in Word to refresh the contents table and page numbers.

  Needs: Python with matplotlib, Node.js (run `npm install` here once), Microsoft Word.
  Usage (from this folder):  .\build.ps1          add -Pdf to also write ERA-Android-Overview.pdf
#>
param([switch]$Pdf)
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
$out = (Resolve-Path '..').Path + '\ERA-Android-Overview.docx'

New-Item -ItemType Directory -Force images | Out-Null
python diagrams.py images
if ($LASTEXITCODE -ne 0) { throw 'diagrams.py failed' }
if (-not (Test-Path node_modules)) { npm install --no-audit --no-fund }
node build.js images $out
if ($LASTEXITCODE -ne 0) { throw 'build.js failed' }

$word = New-Object -ComObject Word.Application
$word.Visible = $false
$word.DisplayAlerts = 0
try {
    $doc = $word.Documents.Open($out)
    $doc.TablesOfContents | ForEach-Object { $_.Update() }
    $doc.Fields.Update() | Out-Null
    $doc.Repaginate()
    Write-Host ("Pages: " + $doc.ComputeStatistics(2))
    $doc.Save()
    if ($Pdf) { $doc.ExportAsFixedFormat(($out -replace '\.docx$', '.pdf'), 17) }
    $doc.Close()
} finally {
    $word.Quit()
    [void][System.Runtime.InteropServices.Marshal]::ReleaseComObject($word)
}
Write-Host "Wrote $out"
