# ============================================================================
# MuseWrite PC (C# / .NET 8 / WPF) build script
#   powershell -ExecutionPolicy Bypass -File pc\build.ps1 [-Clean] [-SkipSelfTest] [-SkipUnified]
# Output:
#   pc\dist\MuseWriteApp\MuseWriteApp.exe   self-contained folder build
#   pc\dist\MuseWrite-v1.0.83-pc.exe        unified launcher (portable + installer)
# ============================================================================
param(
    [switch]$Clean,
    [switch]$SkipSelfTest,
    [switch]$SkipUnified,
    [switch]$SkipMsi,
    [string]$Runtime = "win-x64"
)

$ErrorActionPreference = "Stop"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$root = Split-Path -Parent $here
$version = "1.0.83"
Set-Location $here

function Write-Step([string]$msg) { Write-Host "==> $msg" -ForegroundColor Cyan }
function Write-Ok([string]$msg) { Write-Host "    $msg" -ForegroundColor Green }
function Write-Note([string]$msg) { Write-Host "    $msg" -ForegroundColor Yellow }
function Fail([string]$msg) { Write-Host "!! $msg" -ForegroundColor Red; exit 1 }

function Invoke-Native([string]$exe, [string[]]$argv) {
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        & $exe @argv 2>&1 | ForEach-Object { Write-Host "    $_" }
        return $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prev
    }
}

Write-Step "0/6 environment"
$dotnetCmd = Get-Command dotnet -ErrorAction SilentlyContinue
if (-not $dotnetCmd) { Fail "dotnet not found: install .NET SDK 8" }
$dotnet = $dotnetCmd.Source
$ver = (& $dotnet --version 2>&1 | Out-String).Trim()
Write-Ok "dotnet $ver"
if (-not (Test-Path (Join-Path $here "MuseWrite.App\MuseWrite.App.csproj"))) { Fail "missing MuseWrite.App project" }

if ($Clean) {
    Write-Step "clean dist"
    Get-Process -Name MuseWriteApp, MuseWrite -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
    Start-Sleep -Milliseconds 300
    foreach ($item in @("dist", "dist_onedir")) {
        $full = Join-Path $here $item
        if (Test-Path $full) { Remove-Item -Recurse -Force $full -ErrorAction SilentlyContinue }
    }
    Write-Ok "cleaned"
}

Write-Step "1/6 sync spec resources"
$sync = Join-Path $root "shared\scripts\sync_prompt.mjs"
$node = Get-Command node -ErrorAction SilentlyContinue
if ($node -and (Test-Path $sync)) {
    Push-Location $root
    try { $code = Invoke-Native $node.Source @($sync) } finally { Pop-Location }
    if ($code -ne 0) { Fail "sync_prompt.mjs exit $code" }
    Write-Ok "node sync_prompt.mjs ok"
} else {
    Write-Note "node not found: copy spec files directly"
    $res = Join-Path $here "resources"
    New-Item -ItemType Directory -Force -Path $res, (Join-Path $res "prompt"), (Join-Path $res "prompt\profiles") | Out-Null
    Copy-Item (Join-Path $root "spec\prompt\continue_v1.txt") (Join-Path $res "prompt\continue_v1.txt") -Force
    Copy-Item (Join-Path $root "spec\prompt\dimensions.v2.json") (Join-Path $res "prompt\dimensions.v2.json") -Force
    Copy-Item (Join-Path $root "spec\errors.json") (Join-Path $res "errors.json") -Force
    Copy-Item (Join-Path $root "spec\config.schema.json") (Join-Path $res "config.schema.json") -Force
    Copy-Item (Join-Path $root "spec\vendors.json") (Join-Path $res "vendors.json") -Force
    Copy-Item (Join-Path $root "spec\prompt\profiles\*.txt") (Join-Path $res "prompt\profiles") -Force
    Copy-Item (Join-Path $root "spec\prompt\profiles\INDEX.md") (Join-Path $res "prompt\profiles") -Force
}
# vendors.json is not part of sync_prompt.mjs pairs; keep it copied as well
Copy-Item (Join-Path $root "spec\vendors.json") (Join-Path $here "resources\vendors.json") -Force

Write-Step "2/6 verify prompt sha256"
$srcPrompt = Join-Path $root "spec\prompt\continue_v1.txt"
$dstPrompt = Join-Path $here "resources\prompt\continue_v1.txt"
if (-not (Test-Path $dstPrompt)) { Fail "missing resources\prompt\continue_v1.txt" }
$h1 = (Get-FileHash -Algorithm SHA256 $srcPrompt).Hash
$h2 = (Get-FileHash -Algorithm SHA256 $dstPrompt).Hash
if ($h1 -ne $h2) { Fail "prompt copy mismatch: $h1 vs $h2" }
Write-Ok "sha256 $($h1.Substring(0,16))... match"

Write-Step "3/6 build + run C# selftest"
if ($SkipSelfTest) {
    Write-Note "skipped"
} else {
    $selfProj = Join-Path $here "MuseWrite.SelfTest\MuseWrite.SelfTest.csproj"
    $code = Invoke-Native $dotnet @("build", $selfProj, "-c", "Release", "--nologo")
    if ($code -ne 0) { Fail "selftest build exit $code" }
    $selfExe = Join-Path $here "MuseWrite.SelfTest\bin\Release\net8.0\MuseWrite.SelfTest.exe"
    if (-not (Test-Path $selfExe)) { Fail "selftest exe not found: $selfExe" }
    $code = Invoke-Native $selfExe @("--verbose")
    if ($code -ne 0) { Fail "selftest exit $code, abort" }
    Write-Ok "selftest passed"
}

Write-Step "4/6 dotnet publish (self-contained, folder)"
$appProj = Join-Path $here "MuseWrite.App\MuseWrite.App.csproj"
$publishDir = Join-Path $here "dist\MuseWriteApp"
if (Test-Path $publishDir) { Remove-Item -Recurse -Force $publishDir -ErrorAction SilentlyContinue }
$code = Invoke-Native $dotnet @(
    "publish", $appProj, "-c", "Release", "-r", $Runtime,
    "--self-contained", "true",
    "-p:PublishSingleFile=false", "-p:DebugType=None", "-p:DebugSymbols=false",
    "-o", $publishDir, "--nologo"
)
if ($code -ne 0) { Fail "dotnet publish exit $code" }
$appExe = Join-Path $publishDir "MuseWriteApp.exe"
if (-not (Test-Path $appExe)) { Fail "artifact not found: $appExe" }
foreach ($rel in @("resources\config.schema.json", "resources\errors.json", "resources\vendors.json", "resources\prompt\continue_v1.txt", "assets\musewrite.ico")) {
    if (-not (Test-Path (Join-Path $publishDir $rel))) { Fail "missing published resource: $rel" }
}
Write-Ok "$appExe ($([math]::Round((Get-Item $appExe).Length / 1KB, 1)) KB)"

Write-Step "5/6 payload.zip + unified launcher"
if ($SkipUnified) {
    Write-Note "skipped"
} else {
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $payloadDir = Join-Path $here "dist_onedir"
    New-Item -ItemType Directory -Force -Path $payloadDir | Out-Null
    $payloadZip = Join-Path $payloadDir "payload.zip"
    if (Test-Path $payloadZip) { Remove-Item -Force $payloadZip }
    [System.IO.Compression.ZipFile]::CreateFromDirectory($publishDir, $payloadZip, [System.IO.Compression.CompressionLevel]::Optimal, $false)
    Write-Ok "payload.zip $([math]::Round((Get-Item $payloadZip).Length / 1MB, 2)) MB"
    $csc = Join-Path $env:WINDIR "Microsoft.NET\Framework64\v4.0.30319\csc.exe"
    if (-not (Test-Path $csc)) { Fail "csc.exe not found: $csc" }
    $stub = Join-Path $root "installer\stub.exe"
    $unifiedSrc = Join-Path $root "installer\unified.cs"
    if (-not (Test-Path $stub)) { Fail "missing installer\stub.exe" }
    $unifiedExe = Join-Path $here "dist\MuseWrite.exe"
    $args2 = @(
        "/nologo", "/target:winexe", "/optimize+", "/define:UNIFIED",
        "/out:$unifiedExe",
        "/r:System.Windows.Forms.dll", "/r:System.Drawing.dll", "/r:System.IO.Compression.dll",
        "/resource:$payloadZip,payload.zip", "/resource:$stub,stub.exe",
        $unifiedSrc
    )
    $code = Invoke-Native $csc $args2
    if ($code -ne 0) { Fail "csc exit $code" }
    $versioned = Join-Path $here "dist\MuseWrite-v$version-pc.exe"
    Copy-Item $unifiedExe $versioned -Force
    Write-Ok "$versioned ($([math]::Round((Get-Item $versioned).Length / 1MB, 2)) MB)"
}

Write-Step "6/7 single-file exe + MSI payload"
if ($SkipMsi) {
    Write-Note "skipped"
} else {
    $singleDir = Join-Path $here "dist\single"
    if (Test-Path $singleDir) { Remove-Item -Recurse -Force $singleDir -ErrorAction SilentlyContinue }
    $code = Invoke-Native $dotnet @(
        "publish", $appProj, "-c", "Release", "-r", $Runtime,
        "--self-contained", "true",
        "-p:PublishSingleFile=true", "-p:IncludeNativeLibrariesForSelfExtract=true",
        "-p:EnableCompressionInSingleFile=true", "-p:DebugType=None", "-p:DebugSymbols=false",
        "-o", $singleDir, "--nologo"
    )
    if ($code -ne 0) { Fail "single-file publish exit $code" }
    $singleExe = Join-Path $singleDir "MuseWriteApp.exe"
    if (-not (Test-Path $singleExe)) { Fail "single-file exe not found: $singleExe" }
    $payloadExe = Join-Path $root "installer\payload_exe\MuseWrite.exe"
    New-Item -ItemType Directory -Force -Path (Split-Path $payloadExe) | Out-Null
    Copy-Item $singleExe $payloadExe -Force
    Write-Ok "payload_exe\\MuseWrite.exe updated ($([math]::Round((Get-Item $payloadExe).Length / 1MB, 2)) MB)"
    $wix = Join-Path $env:USERPROFILE ".dotnet\wix5\wix.exe"
    if (Test-Path $wix) {
        Push-Location (Join-Path $root "installer")
        try {
            $code = Invoke-Native $wix @("build", "Product.wxs", "-o", "MuseWrite-$version.msi", "-arch", "x64")
        } finally { Pop-Location }
        if ($code -ne 0) { Fail "wix build exit $code" }
        $msi = Join-Path $root "installer\MuseWrite-$version.msi"
        if (Test-Path $msi) {
            Copy-Item $msi (Join-Path $here "dist\MuseWrite-v$version.msi") -Force
            Write-Ok "MuseWrite-v$version.msi ($([math]::Round((Get-Item $msi).Length / 1MB, 2)) MB)"
        }
    } else {
        Write-Note "wix.exe not found: skipped MSI build"
    }
}

Write-Step "7/7 done"
Write-Host ""
Write-Host "BUILD OK" -ForegroundColor Green
Write-Host "  app:     $publishDir\MuseWriteApp.exe"
if (-not $SkipUnified) { Write-Host "  unified: $here\dist\MuseWrite-v$version-pc.exe" }
if (-not $SkipMsi) { Write-Host "  msi:     $here\dist\MuseWrite-v$version.msi" }
Write-Host "  config:  %LOCALAPPDATA%\MuseWrite\config.json ; hotkey Ctrl+Alt+S opens settings"
exit 0
