# ============================================================================
# 灵感续（MuseWrite）PC 端打包脚本 —— PyInstaller
#
# 用法：
#   powershell -ExecutionPolicy Bypass -File pc\build.ps1
#   powershell -ExecutionPolicy Bypass -File pc\build.ps1 -Clean          # 先清 build/dist
#   powershell -ExecutionPolicy Bypass -File pc\build.ps1 -OneDir         # 目录版，启动更快、便于看日志
#   powershell -ExecutionPolicy Bypass -File pc\build.ps1 -SkipSelftest   # 跳过自检（不建议）
#
# 产物：
#   pc\dist\灵感续.exe（单文件）或 pc\dist\MuseWrite\（目录版）
#
# 说明：
#   * 打包前把 spec/ 的真源（提示词 / 错误码 / 配置 schema）同步到 pc\resources\，
#     并校验提示词 sha256 与 spec 一致（契约 I2）。
#   * 打包前会跑 muse_write.py --selftest，失败直接中止，不产出坏包。
#   * 本文件是 UTF-8 with BOM —— Windows PowerShell 5.1 靠 BOM 才能正确读中文。
#     改这个文件请保持 BOM，否则 5.1 会按 GBK 解析并报语法错误。
# ============================================================================

param(
    [switch]$Clean,
    [switch]$OneDir,
    [switch]$SkipSelftest,
    [string]$Python = ""
)

$ErrorActionPreference = "Stop"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$root = Split-Path -Parent $here
Set-Location $here

function Write-Step([string]$msg) { Write-Host "==> $msg" -ForegroundColor Cyan }
function Write-Ok([string]$msg) { Write-Host "    $msg" -ForegroundColor Green }
function Write-Note([string]$msg) { Write-Host "    $msg" -ForegroundColor Yellow }
function Fail([string]$msg) { Write-Host "!! $msg" -ForegroundColor Red; exit 1 }

function Invoke-Native([string]$exe, [string[]]$argv) {
    # 原生程序写 stderr 时，PowerShell 5.1 配 ErrorActionPreference=Stop 会当成终止错误，
    # 这里临时放宽，成败一律看退出码。
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        & $exe @argv 2>&1 | ForEach-Object { Write-Host "    $_" }
        return $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prev
    }
}

Write-Step "0/6 环境检查"
if (-not $Python) {
    $cmd = Get-Command python -ErrorAction SilentlyContinue
    if (-not $cmd) { Fail "找不到 python。装 Python 3.10+ 并加进 PATH，或用 -Python 指定完整路径。" }
    $Python = $cmd.Source
}
if (-not (Test-Path $Python)) { Fail "Python 不可用：$Python" }
$pyVer = (& $Python -c "import sys;print(sys.version.split()[0])")
$tkVer = (& $Python -c "import tkinter;print(tkinter.TkVersion)")
Write-Ok "Python  $pyVer"
Write-Ok "Tk      $tkVer"
if (-not $pyVer) { Fail "Python 无法执行：$Python" }
if (-not (Test-Path (Join-Path $here "muse_write.py"))) { Fail "缺少 muse_write.py" }

if ($Clean) {
    Write-Step "清理旧的 build / dist / spec"
    foreach ($item in @("build", "dist", "MuseWrite.spec")) {
        $full = Join-Path $here $item
        if (Test-Path $full) { Remove-Item -Recurse -Force $full }
    }
    Write-Ok "已清理"
}

Write-Step "1/6 同步提示词 / 错误码 / 配置 schema 到 pc\resources"
$sync = Join-Path $root "shared\scripts\sync_prompt.mjs"
$node = Get-Command node -ErrorAction SilentlyContinue
if ($node -and (Test-Path $sync)) {
    $code = Invoke-Native $node.Source @($sync)
    if ($code -ne 0) { Fail "sync_prompt.mjs 退出码 $code" }
    Write-Ok "node sync_prompt.mjs 完成"
} else {
    Write-Note "没找到 node，改为直接复制 spec 真源"
    $res = Join-Path $here "resources"
    New-Item -ItemType Directory -Force -Path (Join-Path $res "prompt") | Out-Null
    Copy-Item (Join-Path $root "spec\prompt\continue_v1.txt") (Join-Path $res "prompt\continue_v1.txt") -Force
    Copy-Item (Join-Path $root "spec\errors.json") (Join-Path $res "errors.json") -Force
    Copy-Item (Join-Path $root "spec\config.schema.json") (Join-Path $res "config.schema.json") -Force
}

Write-Step "2/6 校验提示词副本与真源 sha256 一致（契约 I2）"
$srcPrompt = Join-Path $root "spec\prompt\continue_v1.txt"
$dstPrompt = Join-Path $here "resources\prompt\continue_v1.txt"
if (-not (Test-Path $dstPrompt)) { Fail "缺少 resources\prompt\continue_v1.txt" }
$h1 = (Get-FileHash -Algorithm SHA256 $srcPrompt).Hash
$h2 = (Get-FileHash -Algorithm SHA256 $dstPrompt).Hash
if ($h1 -ne $h2) { Fail "提示词副本与真源不一致：$h1 vs $h2（先跑 node shared\scripts\sync_prompt.mjs）" }
Write-Ok "sha256 = $($h1.Substring(0,16))...  一致"

Write-Step "3/6 资源清单"
foreach ($rel in @("resources\prompt\continue_v1.txt", "resources\errors.json", "resources\config.schema.json")) {
    if (-not (Test-Path (Join-Path $here $rel))) { Fail "缺少 $rel" }
    Write-Ok $rel
}

Write-Step "4/6 无网自检（--selftest）"
if ($SkipSelftest) {
    Write-Note "已跳过（-SkipSelftest）"
} else {
    $env:PYTHONIOENCODING = "utf-8"
    $code = Invoke-Native $Python @((Join-Path $here "muse_write.py"), "--selftest")
    if ($code -ne 0) { Fail "自检失败（退出码 $code），不打包。" }
    Write-Ok "自检通过"
}

Write-Step "5/6 检查 PyInstaller"
$prev = $ErrorActionPreference
$ErrorActionPreference = "Continue"
$piRaw = (& $Python -m PyInstaller --version 2>&1 | Out-String).Trim()
$piCode = $LASTEXITCODE
$ErrorActionPreference = $prev
if ($piCode -ne 0) {
    Write-Note "未安装，尝试 pip 安装（离线环境请先手动 pip install pyinstaller）"
    $pipCode = Invoke-Native $Python @("-m", "pip", "install", "--upgrade", "pyinstaller")
    if ($pipCode -ne 0) { Fail "PyInstaller 安装失败（pip 退出码 $pipCode）" }
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    $piRaw = (& $Python -m PyInstaller --version 2>&1 | Out-String).Trim()
    $piCode = $LASTEXITCODE
    $ErrorActionPreference = $prev
    if ($piCode -ne 0) { Fail "PyInstaller 仍不可用：$piRaw" }
}
$piLines = $piRaw -split [char]10 | Where-Object { $_ -match '^[0-9]+\.[0-9]+' }
$piVersion = if ($piLines) { ($piLines | Select-Object -First 1).Trim() } else { "unknown" }
Write-Ok "PyInstaller $piVersion"

Write-Step "6/6 打包"
$extra = @()
if (-not $OneDir) { $extra += "--onefile" }
# --specpath 指到 build\ 后 --add-data 的相对路径会相对 spec 解析，所以这里必须用绝对路径
$resourcesDir = Join-Path $here "resources"
$arguments = $extra + @(
    "--noconfirm", "--clean", "--windowed",
    "--name", "MuseWrite",
    "--add-data", "$resourcesDir;resources",
    "--distpath", "dist",
    "--workpath", "build",
    "--specpath", "build",
    "muse_write.py"
)
Write-Ok "pyinstaller $($arguments -join ' ')"
$buildCode = Invoke-Native $Python (@("-m", "PyInstaller") + $arguments)
if ($buildCode -ne 0) { Fail "PyInstaller 打包失败（退出码 $buildCode）" }

$exe = if ($OneDir) { Join-Path $here "dist\MuseWrite\MuseWrite.exe" } else { Join-Path $here "dist\MuseWrite.exe" }
if (-not (Test-Path $exe)) { Fail "没找到打包产物：$exe" }
$sizeMb = [math]::Round((Get-Item $exe).Length / 1MB, 2)
Write-Ok "$exe  ($sizeMb MB)"

if (-not $OneDir) {
    $friendly = Join-Path $here "dist\灵感续.exe"
    Copy-Item $exe $friendly -Force
    Write-Ok "中文名副本：$friendly"
}

Write-Host ""
Write-Host "打包完成。" -ForegroundColor Green
Write-Host "  运行：$exe"
Write-Host "  首次运行会写 %LOCALAPPDATA%\MuseWrite\config.json；Ctrl+Alt+S 打开设置。"
Write-Host "  热键：Ctrl+Alt+Space 生成；Ctrl+Alt+1/2/3 直接回填；Ctrl+Alt+X 收面板。"
exit 0
