$msi = "C:\Users\congge\Documents\dsh\muse-write\installer\MuseWrite-1.0.1.msi"
Start-Process msiexec -ArgumentList '/x', ('"' + $msi + '"'), '/qn' -Wait
"uninstalled=" + (-not (Test-Path "C:\Program Files\MuseWrite\MuseWrite.exe"))
$p = Start-Process msiexec -ArgumentList '/i', ('"' + $msi + '"'), '/qn' -Wait -PassThru
"install_exit=" + $p.ExitCode
"exe=" + (Test-Path "C:\Program Files\MuseWrite\MuseWrite.exe")
"startmenu=" + (Test-Path "C:\ProgramData\Microsoft\Windows\Start Menu\Programs\灵感续\灵感续.lnk")
"desktop=" + (Test-Path ([Environment]::GetFolderPath('CommonDesktopDirectory') + "\灵感续.lnk"))
