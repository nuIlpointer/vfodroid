$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$nativeDir = Join-Path $root 'native'
$jniDir = Join-Path $root 'app\src\main\jniLibs'

function Resolve-NdkDir {
    if ($env:ANDROID_NDK_HOME -and (Test-Path $env:ANDROID_NDK_HOME)) {
        return $env:ANDROID_NDK_HOME
    }
    if ($env:ANDROID_NDK_ROOT -and (Test-Path $env:ANDROID_NDK_ROOT)) {
        return $env:ANDROID_NDK_ROOT
    }
    $sdkCandidates = @()
    if ($env:ANDROID_HOME) { $sdkCandidates += $env:ANDROID_HOME }
    if ($env:ANDROID_SDK_ROOT) { $sdkCandidates += $env:ANDROID_SDK_ROOT }
    if ($env:LOCALAPPDATA) { $sdkCandidates += (Join-Path $env:LOCALAPPDATA 'Android\Sdk') }
    foreach ($sdk in ($sdkCandidates | Select-Object -Unique)) {
        $ndkParent = Join-Path $sdk 'ndk'
        if (Test-Path $ndkParent) {
            $versions = Get-ChildItem -Path $ndkParent -Directory | Sort-Object Name -Descending
            if ($versions.Count -gt 0) {
                return $versions[0].FullName
            }
        }
    }
    throw "Android NDK not found. Set ANDROID_NDK_HOME or install NDK via Android SDK Manager."
}

$ndkDir = Resolve-NdkDir
$binDir = Join-Path $ndkDir 'toolchains\llvm\prebuilt\windows-x86_64\bin'
if (-not (Test-Path $binDir)) {
    throw "Android NDK LLVM prebuilt bin directory not found: $binDir"
}

$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_AR = Join-Path $binDir 'llvm-ar.exe'
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER = Join-Path $binDir 'aarch64-linux-android27-clang.cmd'
$env:CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_AR = Join-Path $binDir 'llvm-ar.exe'
$env:CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER = Join-Path $binDir 'armv7a-linux-androideabi27-clang.cmd'

$env:PATH = "$env:USERPROFILE\.cargo\bin;$env:PATH"
Set-Location $nativeDir

Write-Output "Using Android NDK: $ndkDir"
Write-Output "Building libbandscope_engine.so for aarch64-linux-android..."
cargo build --release --target aarch64-linux-android -p bandscope-engine
if ($LASTEXITCODE -ne 0) { throw "aarch64 build failed" }

Write-Output "Building libbandscope_engine.so for armv7-linux-androideabi..."
cargo build --release --target armv7-linux-androideabi -p bandscope-engine
if ($LASTEXITCODE -ne 0) { throw "armv7 build failed" }

$arm64Out = Join-Path $jniDir 'arm64-v8a'
$arm32Out = Join-Path $jniDir 'armeabi-v7a'
New-Item -ItemType Directory -Force -Path $arm64Out, $arm32Out | Out-Null

Copy-Item -Force (Join-Path $nativeDir 'target\aarch64-linux-android\release\libbandscope_engine.so') (Join-Path $arm64Out 'libbandscope_engine.so')
Copy-Item -Force (Join-Path $nativeDir 'target\armv7-linux-androideabi\release\libbandscope_engine.so') (Join-Path $arm32Out 'libbandscope_engine.so')

Write-Output "Native libraries updated:"
Get-Item (Join-Path $arm64Out 'libbandscope_engine.so'), (Join-Path $arm32Out 'libbandscope_engine.so') | Select-Object FullName, Length
