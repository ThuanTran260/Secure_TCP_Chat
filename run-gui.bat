@echo off
REM Opens one chat GUI window. Double-click again for each extra account.
cd /d "%~dp0"

REM Rebuild when the jar is missing or any file under src or pom.xml is newer than it.
REM Any other output (including a failed PowerShell call) also rebuilds, so a stale jar never runs.
set "JAR_STATE="
for /f "usebackq delims=" %%S in (`powershell -NoProfile -Command "$jar = 'target\secure-tcp-chat.jar'; if (-not (Test-Path $jar)) { 'rebuild' } else { $t = (Get-Item $jar).LastWriteTime; $f = @(Get-ChildItem -Path src -Recurse -File) + @(Get-Item pom.xml); if ($f | Where-Object { $_.LastWriteTime -gt $t }) { 'rebuild' } else { 'up to date' } }"`) do set "JAR_STATE=%%S"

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
