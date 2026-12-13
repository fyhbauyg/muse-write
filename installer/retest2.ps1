$msi = "C:\Users\congge\Documents\dsh\muse-write\installer\MuseWrite-1.0.1.msi"
Get-CimInstance Win32_Product -ErrorAction SilentlyContinue | Where-Object { $_.Name -like '*MuseWrite*' } | ForEach-Object { "uninstalling " + $_.Name; $_.InvokeMethod('Uninstall', $null) | Out-Null }
Start-Sleep -Seconds 3
"exe_after_uninstall=" + (Test-Path "C:\Program Files\MuseWrite\MuseWrite.exe")
$p = Start-Process msiexec -ArgumentList '/i', ('"' + $msi + '"'), '/qn' -Wait -PassThru
"install_exit=" + $p.ExitCode
"exe=" + (Test-Path "C:\Program Files\MuseWrite\MuseWrite.exe")
"startmenu=" + (Test-Path "C:\ProgramData\Microsoft\Windows\Start Menu\Programs\灵感续\灵感续.lnk")
"desktop=" + (Test-Path ([Environment]::GetFolderPath('CommonDesktopDirectory') + "\灵感续.lnk"))
"menu_tree=" + ((Get-ChildItem "C:\ProgramData\Microsoft\Windows\Start Menu\Programs" -ErrorAction SilentlyContinue | Where-Object { $_.Name -match 'Muse|灵感' } | Select-Object -ExpandProperty Name) -join ',')
