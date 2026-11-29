@echo off
REM Opens one chat GUI window. Double-click again for each extra account.
cd /d "%~dp0"

REM Rebuild when the jar is missing, or when pom.xml or any file or folder under src is newer than it
REM (folder times catch deleted and renamed files). A failed check also rebuilds.
set "JAR_STATE="
for /f "usebackq delims=" %%S in (`powershell -NoProfile -Command "$ErrorActionPreference = 'Stop'; try { $jar = 'target\secure-tcp-chat.jar'; if (-not (Test-Path $jar)) { 'rebuild' } else { $t = (Get-Item $jar).LastWriteTime; $f = @(Get-Item src, pom.xml) + @(Get-ChildItem -Path src -Recurse); if ($f | Where-Object { $_.Refresh(); $_.LastWriteTime -gt $t }) { 'rebuild' } else { 'up to date' } } } catch { 'rebuild' }"`) do set "JAR_STATE=%%S"

if not "%JAR_STATE%"=="up to date" (
    echo Jar chua co hoac ma nguon moi hon jar, dang build...
    call mvn -q package -DskipTests
    if errorlevel 1 (
        echo Build that bai.
        pause
        exit /b 1
    )
)

java --enable-native-access=ALL-UNNAMED -jar target\secure-tcp-chat.jar
if errorlevel 1 pause
