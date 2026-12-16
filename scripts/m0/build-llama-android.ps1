<#
.SYNOPSIS
  Cross-compiles llama.cpp's llama-bench and llama-server for Android arm64 (CPU backend) with the NDK.
  Output: %LOCALAPPDATA%\ERA-m0\llama-android\bin\  (or $env:ERA_M0_CACHE; outside OneDrive)
.NOTES
  - CPU only on purpose: PLAN.md R5.2. The OpenCL (Adreno) build is a later, optional step once the
    device probe confirms an Adreno 7xx/8xx GPU (R5.3).
  - Static binaries, 16 KB page-aligned (R5.9).
  - -march=armv8.2-a+dotprod+fp16 runs on every mid-range core from Cortex-A76/A55 onwards.
#>
param([switch]$Clean)
$ErrorActionPreference = 'Stop'
$cache = if ($env:ERA_M0_CACHE) { $env:ERA_M0_CACHE } else { "$env:LOCALAPPDATA\ERA-m0" }
$tag = (Get-Content "$PSScriptRoot\models.m0.json" -Raw | ConvertFrom-Json).llama_cpp_tag
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$ndk = Get-ChildItem "$sdk\ndk" -Directory | Sort-Object Name -Descending | Select-Object -First 1
$cmakeDir = Get-ChildItem "$sdk\cmake" -Directory | Sort-Object Name -Descending | Select-Object -First 1
$cmake = Join-Path $cmakeDir.FullName 'bin\cmake.exe'
$ninja = Join-Path $cmakeDir.FullName 'bin\ninja.exe'
Write-Host "NDK $($ndk.Name), CMake $($cmakeDir.Name), llama.cpp $tag"

$src = Join-Path $cache 'llama.cpp'
if (-not (Test-Path $src)) {
    git clone --depth 1 --branch $tag https://github.com/ggml-org/llama.cpp $src
    if ($LASTEXITCODE -ne 0) { throw 'git clone failed' }
}
$build = Join-Path $cache 'llama-android\build'
$bin = Join-Path $cache 'llama-android\bin'
if ($Clean -and (Test-Path $build)) { Remove-Item -Recurse -Force $build }
New-Item -ItemType Directory -Force $bin | Out-Null

$arch = '-march=armv8.2-a+dotprod+fp16'
& $cmake -G Ninja -S $src -B $build `
    "-DCMAKE_MAKE_PROGRAM=$ninja" `
    "-DCMAKE_TOOLCHAIN_FILE=$($ndk.FullName)\build\cmake\android.toolchain.cmake" `
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-31 `
    -DCMAKE_BUILD_TYPE=Release `
    -DBUILD_SHARED_LIBS=OFF -DGGML_NATIVE=OFF -DGGML_OPENMP=OFF -DGGML_LLAMAFILE=OFF `
    -DLLAMA_CURL=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF `
    "-DCMAKE_C_FLAGS=$arch" "-DCMAKE_CXX_FLAGS=$arch" `
    "-DCMAKE_EXE_LINKER_FLAGS=-Wl,-z,max-page-size=16384"
if ($LASTEXITCODE -ne 0) { throw 'cmake configure failed' }

$targets = 'llama-bench', 'llama-server'
& $cmake --build $build --config Release -j $env:NUMBER_OF_PROCESSORS --target $targets
if ($LASTEXITCODE -ne 0) { throw 'build failed' }

foreach ($t in $targets) {
    $exe = Get-ChildItem $build -Recurse -File -Filter $t | Select-Object -First 1
    if (-not $exe) { throw "built binary not found: $t" }
    Copy-Item $exe.FullName (Join-Path $bin $t) -Force
}
# Strip debug symbols: unstripped they are ~350 MB, too much for a phone with little free space
$strip = Get-ChildItem "$($ndk.FullName)\toolchains\llvm\prebuilt\*\bin\llvm-strip.exe" | Select-Object -First 1
foreach ($t in $targets) {
    & $strip.FullName --strip-unneeded (Join-Path $bin $t)
    if ($LASTEXITCODE -ne 0) { throw "strip failed: $t" }
    Write-Host ("{0,-14} {1:N1} MB" -f $t, ((Get-Item (Join-Path $bin $t)).Length / 1MB))
}
# Verify 16 KB alignment of the LOAD segments
$readelf = Get-ChildItem "$($ndk.FullName)\toolchains\llvm\prebuilt\*\bin\llvm-readelf.exe" | Select-Object -First 1
foreach ($t in $targets) {
    $align = & $readelf.FullName -lW (Join-Path $bin $t) | Select-String 'LOAD' | ForEach-Object { ($_ -split '\s+')[-1] }
    Write-Host ("{0,-14} LOAD alignment: {1}" -f $t, ($align -join ', '))
}
Write-Host "Binaries in $bin"
