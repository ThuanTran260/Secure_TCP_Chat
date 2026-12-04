@echo off
REM Client launcher for LAN machines: asks for the server IP, checks the TLS connection,
REM remembers the IP in client.properties and opens the chat GUI locked to that server.
REM Put secure-tcp-chat.jar and server.crt (both from the server owner) next to this file;
REM on the dev machine target\ and certificates\client\ are used as a fallback.
setlocal
cd /d "%~dp0"

REM Java: JAVA_HOME first, then the first java on PATH. javaw comes from the same folder.
set "JAVA="
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "JAVA=%JAVA_HOME%\bin\java.exe"
if not defined JAVA for /f "delims=" %%J in ('where java 2^>nul') do if not defined JAVA set "JAVA=%%J"
if not defined JAVA goto :no_java
for %%J in ("%JAVA%") do set "JAVAW=%%~dpJjavaw.exe"
if not exist "%JAVAW%" set "JAVAW=%JAVA%"

REM Files next to this script win over the build output of the dev machine.
set "JAR=secure-tcp-chat.jar"
if not exist "%JAR%" set "JAR=target\secure-tcp-chat.jar"
if not exist "%JAR%" goto :no_jar
for %%F in ("%JAR%") do set "JAR=%%~fF"

REM A missing certificate is reported by ConnectCheck (exit code 3).
set "CERT=server.crt"
if not exist "%CERT%" set "CERT=certificates\client\server.crt"
for %%F in ("%CERT%") do set "CERT=%%~fF"

REM IP remembered by the last successful check.
set "LAST="
if exist "client.properties" for /f "usebackq tokens=1,* delims==" %%A in ("client.properties") do if "%%A"=="server.host" set "LAST=%%B"

:ask_ip
set "IP="
if defined LAST goto :ask_ip_with_last
set /p "IP=Nhap dia chi IP may chu: "
goto :check_ip

:ask_ip_with_last
set /p "IP=Nhap dia chi IP may chu [%LAST%]: "
if not defined IP set "IP=%LAST%"

:check_ip
if not defined IP goto :ask_ip

"%JAVA%" -cp "%JAR%" com.example.securechat.client.ConnectCheck %IP% --cert "%CERT%" --save client.properties
set "CODE=%ERRORLEVEL%"
if %CODE% EQU 0 goto :launch
if %CODE% EQU 1 goto :java_failed

REM ConnectCheck already printed the reason.
set "AGAIN="
set /p "AGAIN=Thu lai? (Y/n): "
if /i "%AGAIN%"=="n" exit /b %CODE%
goto :ask_ip

:launch
echo Dang mo giao dien...
start "" "%JAVAW%" --enable-native-access=ALL-UNNAMED -jar "%JAR%" --host %IP% --port 5000 --cert "%CERT%"
exit /b 0

:no_java
echo Khong tim thay Java. Hay cai Java 17 tro len (vi du Eclipse Temurin 17) roi chay lai.
pause
exit /b 1

:no_jar
echo Khong tim thay secure-tcp-chat.jar. Hay xin file nay tu may chu va dat canh connect.bat.
pause
exit /b 1

:java_failed
echo Khong chay duoc Java. Can Java 17 tro len (go: java -version).
pause
exit /b 1
