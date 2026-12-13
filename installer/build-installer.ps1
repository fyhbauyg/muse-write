# 生成 MSI 与安装版 exe（需要 WiX v5 工具：dotnet tool install wix --version 5.0.2 --tool-path <dir>）
param(
  [string]$Wix = "$env:USERPROFILE\.dotnet\wix5\wix.exe",
  [string]$BalExt = "$env:USERPROFILE\.wix\extensions\WixToolset.Bal.wixext\5.0.2\wixext5\WixToolset.BootstrapperApplications.wixext.dll"
)
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot
& $Wix build Product.wxs -o MuseWrite-1.0.1.msi -arch x64
& $Wix build Bundle.wxs -ext $BalExt -o MuseWrite-1.0.1-setup.exe
Get-ChildItem *.msi, *-setup.exe | Select-Object Name, Length
Get-FileHash MuseWrite-1.0.1.msi, MuseWrite-1.0.1-setup.exe -Algorithm SHA256 | Select-Object Path, Hash
