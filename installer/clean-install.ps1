$root = 'HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall'
$codes = @()
Get-ChildItem $root -ErrorAction SilentlyContinue | ForEach-Object {
  $p = Get-ItemProperty $_.PSPath -ErrorAction SilentlyContinue
  if ($p.DisplayName -match 'MuseWrite') { $codes += $_.PSChildName }
}
"found=" + ($codes -join ',')
foreach ($c in $codes) {
  if ($c -match '^\{[0-9A-Fa-f-]+\}$') {
    Start-Process msiexec -ArgumentList '/x', $c, '/qn' -Wait
    "uninstalled $c"
  }
}
Start-Sleep -Seconds 2
"exe_after_uninstall=" + (Test-Path "C:\Program Files\MuseWrite\MuseWrite.exe")
$msi = "C:\Users\congge\Documents\dsh\muse-write\installer\MuseWrite-1.0.1.msi"
$p = Start-Process msiexec -ArgumentList '/i', ('"' + $msi + '"'), '/qn' -Wait -PassThru
"install_exit=" + $p.ExitCode
"exe=" + (Test-Path "C:\Program Files\MuseWrite\MuseWrite.exe")
"startmenu=" + (Test-Path "C:\ProgramData\Microsoft\Windows\Start Menu\Programs\灵感续\灵感续.lnk")
"desktop=" + (Test-Path ([Environment]::GetFolderPath('CommonDesktopDirectory') + "\灵感续.lnk"))
