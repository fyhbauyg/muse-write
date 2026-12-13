@echo off
rem MuseWrite Android 构建脚本（Windows）
rem AGP 8.13 需要 JDK 17+。按以下顺序找 JDK：%JAVA_HOME_17% -> %JAVA_HOME% -> 常见安装路径
rem 按以下顺序找 Gradle：%GRADLE_HOME% -> gradlew.bat -> %USERPROFILE%\.gradle\wrapper\dists 下任意 gradle-*。
setlocal enabledelayedexpansion
cd /d "%~dp0"

if defined JAVA_HOME_17 set "JAVA_HOME=%JAVA_HOME_17%"
if not exist "%JAVA_HOME%\bin\java.exe" (
  for %%D in ("C:\Program Files\Java\jdk-17" "C:\Program Files\Java\jdk-21" "C:\Program Files\Eclipse Adoptium\jdk-17") do (
    if exist "%%~D\bin\java.exe" set "JAVA_HOME=%%~D"
  )
)
if not exist "%JAVA_HOME%\bin\java.exe" (
  echo [MuseWrite] 未找到 JDK 17+，请设置 JAVA_HOME 后重试。
  exit /b 1
)

set "GRADLE="
if exist "%~dp0gradlew.bat" set "GRADLE=%~dp0gradlew.bat"
if not defined GRADLE if defined GRADLE_HOME if exist "%GRADLE_HOME%\bin\gradle.bat" set "GRADLE=%GRADLE_HOME%\bin\gradle.bat"
for %%G in ("%USERPROFILE%\.gradle\wrapper\dists\gradle-*\*\gradle-*\bin\gradle.bat") do (
  if not defined GRADLE if exist "%%~G" set "GRADLE=%%~G"
)
if not defined GRADLE (
  echo [MuseWrite] 未找到 Gradle，请设置 GRADLE_HOME 或放入 gradlew.bat。
  exit /b 1
)

if "%1"=="" ( set "TASK=assembleDebug" ) else ( set "TASK=%*" )

call "%GRADLE%" %TASK% --no-daemon
exit /b %ERRORLEVEL%
