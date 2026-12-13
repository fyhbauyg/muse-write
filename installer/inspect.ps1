"--- tree"
Get-ChildItem "C:\Program Files\MuseWrite" | Select-Object Name,Length | Format-Table -AutoSize | Out-String
"--- startmenu dirs"
Get-ChildItem "C:\ProgramData\Microsoft\Windows\Start Menu\Programs" | Where-Object { $_.Name -match 'Muse|灵感' } | Select-Object -ExpandProperty FullName
"--- arp (all, filtered)"
Get-ItemProperty 'HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\*' -ErrorAction SilentlyContinue | Where-Object { $_.DisplayName -match 'Muse' } | Select-Object DisplayName,DisplayVersion,InstallLocation | Format-List | Out-String
"--- arp key count"
(Get-ChildItem 'HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall').Count
