@echo off
REM Starts the chat server on MySQL storage. Prompts for the keystore password and the MySQL password
REM unless CHAT_CERT_PASSWORD / CHAT_DB_PASSWORD are already set. Extra arguments go to the server.
setlocal
cd /d "%~dp0"

REM The arguments reach java through this variable, so that quotes or & in them cannot break the
REM PowerShell line below. No quotes around the assignment: the arguments bring their own.
set CHAT_SERVER_ARGS=--storage mysql %*

if not exist "target\secure-tcp-chat.jar" (
    echo Chua co target\secure-tcp-chat.jar, dang build...
    call mvn -q package -DskipTests
    if errorlevel 1 goto :fail
)

REM Passwords are read as SecureStrings so they are not echoed, then handed to java via the environment.
REM --%% makes PowerShell pass the rest of the line to java as written, expanding only the variable.
powershell -NoProfile -Command "function Read-Secret($prompt) { $s = Read-Host $prompt -AsSecureString; [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($s)) }; if (-not $env:CHAT_CERT_PASSWORD) { $env:CHAT_CERT_PASSWORD = Read-Secret 'Nhap mat khau keystore' }; if (-not $env:CHAT_DB_PASSWORD) { $env:CHAT_DB_PASSWORD = Read-Secret 'Nhap mat khau MySQL (chatapp)' }; java --enable-native-access=ALL-UNNAMED -cp target/secure-tcp-chat.jar com.example.securechat.server.ServerMain --%% %%CHAT_SERVER_ARGS%%"
goto :done

:fail
echo Build that bai.

:done
echo.
echo Server da dung.
pause
