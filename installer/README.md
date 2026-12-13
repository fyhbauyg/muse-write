# 安装版（MSI / setup.exe）

| 产物 | 说明 |
|---|---|
| `MuseWrite-1.0.1.msi` | 标准 Windows Installer 包：装到 `C:\Program Files\MuseWrite`，在「开始菜单 / 公共桌面」各建一个「灵感续」快捷方式，控制面板可正常卸载 |
| `MuseWrite-1.0.1-setup.exe` | WiX Burn 引导程序（安装向导），内部携带同一个 MSI；双击即向导，`/quiet` 静默 |

## 构建

```powershell
# 一次性准备工具（无需管理员）
dotnet tool install wix --version 5.0.2 --tool-path $env:USERPROFILE\.dotnet\wix5
$env:USERPROFILE\.dotnet\wix5\wix.exe extension add -g WixToolset.Bal.wixext/5.0.2

# 出包
powershell -File build-installer.ps1
```

> 注意：WiX 7 及以上要求接受 OSMF 协议，本项目固定用 **WiX 5.0.2**（免费可用）。

## 已验证行为（本机实测）

- `msiexec /i MuseWrite-1.0.1.msi /qn` → 退出码 0，`C:\Program Files\MuseWrite\MuseWrite.exe` 存在（11,940,417 B）
- 开始菜单 `C:\ProgramData\Microsoft\Windows\Start Menu\Programs\灵感续\灵感续.lnk` ✅
- 公共桌面 `C:\Users\Public\Desktop\灵感续.lnk` ✅
- 控制面板卸载项：**灵感续 MuseWrite 1.0.1** ✅
- 卸载后程序目录清空 ✅
- `MuseWrite-1.0.1-setup.exe /quiet` → 退出码 0，装好可运行，卸载同样干净 ✅
