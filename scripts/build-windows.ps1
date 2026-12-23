# Windows 版 (VfoDroid.exe) をビルドする。Android SDK / NDK は不要。
#   .\scripts\build-windows.ps1          実行ファイル一式を作る
#   .\scripts\build-windows.ps1 -Msi     加えて MSI インストーラーを作る
#   .\scripts\build-windows.ps1 -Test    先に Rust / Kotlin のテストを実行する
param(
    [switch]$Msi,
    [switch]$Test
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot

function Test-Jdk17([string]$dir) {
    if (-not $dir -or -not (Test-Path (Join-Path $dir 'bin\jpackage.exe'))) { return $false }
    $release = Join-Path $dir 'release'
    return (Test-Path $release) -and (Select-String -Path $release -Pattern 'JAVA_VERSION="17' -Quiet)
}

if (-not (Test-Jdk17 $env:JAVA_HOME)) {
    $candidates = @(Join-Path $env:USERPROFILE '.local\toolchains\jdk-17')
    $candidates += Get-ChildItem -Directory -ErrorAction SilentlyContinue -Path @(
        "$env:ProgramFiles\Eclipse Adoptium\jdk-17*",
        "$env:ProgramFiles\Microsoft\jdk-17*",
        "$env:ProgramFiles\Java\jdk-17*"
    ) | ForEach-Object { $_.FullName }
    $jdk = $candidates | Where-Object { Test-Jdk17 $_ } | Select-Object -First 1
    if (-not $jdk) { throw 'JDK 17 が見つかりません。JAVA_HOME を設定してください。' }
    $env:JAVA_HOME = $jdk
}
Write-Output "JDK: $env:JAVA_HOME"

$tasks = @()
if ($Test) {
    $cargo = Join-Path $env:USERPROFILE '.cargo\bin\cargo.exe'
    if (-not (Test-Path $cargo)) { $cargo = 'cargo' }
    Push-Location (Join-Path $root 'native')
    try {
        & $cargo test --release --locked -p bandscope-engine
        if ($LASTEXITCODE -ne 0) { throw 'Rust のテストに失敗しました' }
    } finally {
        Pop-Location
    }
    $tasks += ':desktop:test'
}
$tasks += ':desktop:createDistributable'
if ($Msi) { $tasks += ':desktop:packageMsi' }

Push-Location $root
try {
    & .\gradlew.bat '-PdesktopOnly=true' @tasks
    if ($LASTEXITCODE -ne 0) { throw 'ビルドに失敗しました' }
} finally {
    Pop-Location
}

Write-Output '出力:'
Get-ChildItem (Join-Path $root 'desktop\build\compose\binaries\main') -Recurse -Include 'VfoDroid.exe', '*.msi' |
    ForEach-Object { $_.FullName }
