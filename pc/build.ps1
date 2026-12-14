# ============================================================================
# 灵感续（MuseWrite）PC 端打包脚本 —— PyInstaller
#   powershell -ExecutionPolicy Bypass -File pc\build.ps1 [-Clean] [-OneDir] [-SkipSelftest]
# 产物：pc\dist\灵感续.exe（单文件）或 pc\dist\MuseWrite\（目录版）
# 注意：本文件是 UTF-8 with BOM —— Windows PowerShell 5.1 靠 BOM 才能正确读中文，
#       用编辑器改动时务必保持 BOM，否则会按 GBK 解析并报语法错误。
# ============================================================================
param(
    [switch]$Clean,
    [switch]$OneDir,
    [switch]$SkipSelftest,
    [string]$Python = ""
)

$ErrorActionPreference = "Stop"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$iconPath = Join-Path (Split-Path -Parent $here) "pc\assets\musewrite.ico"
$root = Split-Path -Parent $here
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
if (-not $Python) {
    $cmd = Get-Command python -ErrorAction SilentlyContinue
    if (-not $cmd) { Fail "python 未找到：装 Python 3.10+ 并加入 PATH，或用 -Python 指定。" }
    $Python = $cmd.Source
}
if (-not (Test-Path $Python)) { Fail "Python 不可用：$Python" }
$pyVer = (& $Python -c "import sys;print(sys.version.split()[0])")
$tkVer = (& $Python -c "import tkinter;print(tkinter.TkVersion)")
Write-Ok "Python $pyVer / Tk $tkVer"
if (-not (Test-Path (Join-Path $here "muse_write.py"))) { Fail "缺少 muse_write.py" }

if ($Clean) {
    Write-Step "clean build / dist"
    Get-Process -Name MuseWrite, 灵感续 -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
    Start-Sleep -Milliseconds 300
    foreach ($item in @("build", "dist", "MuseWrite.spec")) {
        $full = Join-Path $here $item
        if (Test-Path $full) { Remove-Item -Recurse -Force $full -ErrorAction SilentlyContinue }
    }
    Write-Ok "cleaned"
}

Write-Step "1/6 sync prompt / errors / schema into pc\resources"
$sync = Join-Path $root "shared\scripts\sync_prompt.mjs"
$node = Get-Command node -ErrorAction SilentlyContinue
if ($node -and (Test-Path $sync)) {
    # sync_prompt.mjs 用 process.cwd() 解析 spec/，必须在仓库根目录执行
    Push-Location $root
    try { $code = Invoke-Native $node.Source @($sync) } finally { Pop-Location }
    if ($code -ne 0) { Fail "sync_prompt.mjs exit $code" }
    Write-Ok "node sync_prompt.mjs ok"
} else {
    Write-Note "node not found: copy spec/ directly"
    $res = Join-Path $here "resources"
    New-Item -ItemType Directory -Force -Path (Join-Path $res "prompt") | Out-Null
    Copy-Item (Join-Path $root "spec\prompt\continue_v1.txt") (Join-Path $res "prompt\continue_v1.txt") -Force
    Copy-Item (Join-Path $root "spec\errors.json") (Join-Path $res "errors.json") -Force
    Copy-Item (Join-Path $root "spec\config.schema.json") (Join-Path $res "config.schema.json") -Force
}

Write-Step "2/6 verify prompt sha256 (contract I2)"
$srcPrompt = Join-Path $root "spec\prompt\continue_v1.txt"
$dstPrompt = Join-Path $here "resources\prompt\continue_v1.txt"
if (-not (Test-Path $dstPrompt)) { Fail "missing resources\prompt\continue_v1.txt" }
$h1 = (Get-FileHash -Algorithm SHA256 $srcPrompt).Hash
$h2 = (Get-FileHash -Algorithm SHA256 $dstPrompt).Hash
if ($h1 -ne $h2) { Fail "prompt copy mismatch: $h1 vs $h2" }
Write-Ok "sha256 $($h1.Substring(0,16))... match"

Write-Step "3/6 resource checklist"
foreach ($rel in @("resources\prompt\continue_v1.txt", "resources\errors.json", "resources\config.schema.json")) {
    if (-not (Test-Path (Join-Path $here $rel))) { Fail "missing $rel" }
    Write-Ok $rel
}

Write-Step "4/6 offline selftest"
if ($SkipSelftest) {
    Write-Note "skipped"
} else {
    $env:PYTHONIOENCODING = "utf-8"
    $code = Invoke-Native $Python @((Join-Path $here "muse_write.py"), "--selftest")
    if ($code -ne 0) { Fail "selftest exit $code, abort" }
    Write-Ok "selftest passed"
}

Write-Step "5/6 check PyInstaller"
$prev = $ErrorActionPreference
$ErrorActionPreference = "Continue"
$piRaw = (& $Python -m PyInstaller --version 2>&1 | Out-String).Trim()
$piCode = $LASTEXITCODE
$ErrorActionPreference = $prev
if ($piCode -ne 0) {
    Write-Note "not installed, run pip install"
    $pipCode = Invoke-Native $Python @("-m", "pip", "install", "--upgrade", "pyinstaller")
    if ($pipCode -ne 0) { Fail "pip install pyinstaller exit $pipCode" }
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    $piRaw = (& $Python -m PyInstaller --version 2>&1 | Out-String).Trim()
    $piCode = $LASTEXITCODE
    $ErrorActionPreference = $prev
    if ($piCode -ne 0) { Fail "pyinstaller unavailable: $piRaw" }
}
$piLines = $piRaw -split [char]10 | Where-Object { $_ -match '^[0-9]+\.[0-9]+' }
$piVersion = if ($piLines) { ($piLines | Select-Object -First 1).Trim() } else { "unknown" }
Write-Ok "PyInstaller $piVersion"

Write-Step "6/6 build"
$extra = @()
if (-not $OneDir) { $extra += "--onefile" }
$resourcesDir = Join-Path $here "resources"
$arguments = $extra + @(
    "--noconfirm", "--clean", "--windowed",
    "--icon", "$iconPath",
    "--name", "MuseWrite",
    "--add-data", "$resourcesDir;resources",
    "--distpath", "dist",
    "--workpath", "build",
    "--specpath", "build",
    "muse_write.py"
)
Write-Ok "pyinstaller $($arguments -join ' ')"
$buildCode = Invoke-Native $Python (@("-m", "PyInstaller") + $arguments)
if ($buildCode -ne 0) { Fail "pyinstaller exit $buildCode" }

$exe = if ($OneDir) { Join-Path $here "dist\MuseWrite\MuseWrite.exe" } else { Join-Path $here "dist\MuseWrite.exe" }
if (-not (Test-Path $exe)) { Fail "artifact not found: $exe" }
$sizeMb = [math]::Round((Get-Item $exe).Length / 1MB, 2)
Write-Ok "$exe ($sizeMb MB)"

if (-not $OneDir) {
    $friendly = Join-Path $here "dist\灵感续.exe"
    Copy-Item $exe $friendly -Force
    Write-Ok "copy: $friendly"
}

Write-Host ""
Write-Host "BUILD OK" -ForegroundColor Green
Write-Host "  run: $exe"
Write-Host "  config: %LOCALAPPDATA%\MuseWrite\config.json ; hotkey Ctrl+Alt+S opens settings"
exit 0
