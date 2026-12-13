function Uninstall-MuseWrite {
  $codes = @()
  Get-ChildItem 'HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall' -ErrorAction SilentlyContinue | ForEach-Object {
    $x = Get-ItemProperty $_.PSPath -ErrorAction SilentlyContinue
    if ($x.DisplayName -match 'MuseWrite') { $codes += $_.PSChildName }
  }
  foreach ($c in $codes) { Start-Process msiexec -ArgumentList '/x', $c, '/qn' -Wait }
  $codes.Count
}
"uninstalled_count=" + (Uninstall-MuseWrite)
Start-Sleep 2
"exe_after_uninstall=" + (Test-Path 'C:\Program Files\MuseWrite\MuseWrite.exe')
$setup = 'C:\Users\congge\Documents\dsh\muse-write\installer\MuseWrite-1.0.1-setup.exe'
$p = Start-Process $setup -ArgumentList '/quiet', '/norestart' -Wait -PassThru
"setup_exit=" + $p.ExitCode
"exe_after_setup=" + (Test-Path 'C:\Program Files\MuseWrite\MuseWrite.exe')
"uninstalled_count2=" + (Uninstall-MuseWrite)
Start-Sleep 2
"exe_after_second_uninstall=" + (Test-Path 'C:\Program Files\MuseWrite\MuseWrite.exe')
