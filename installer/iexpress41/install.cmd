@echo off
powershell -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -Command "Start-Process msiexec.exe -ArgumentList '/i ""%~dp0MuseWrite-1.0.41.msi"" /qb' -Verb RunAs -Wait"
exit