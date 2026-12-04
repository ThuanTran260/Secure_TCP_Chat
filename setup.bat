@echo off
REM One-time setup on the server machine: picks the LAN IP, generates the TLS certificates with that IP
REM in the SAN, builds the jar and prints the two files to send to client machines.
REM The keystore password is chosen here and is not stored anywhere; remember it for run-server.bat.
setlocal
cd /d "%~dp0"

REM Default IPv4: the adapter of the default route with the lowest metric.
set "DETECTED_IP="
for /f "usebackq delims=" %%I in (`powershell -NoProfile -Command "(Get-NetRoute -DestinationPrefix 0.0.0.0/0 | Sort-Object RouteMetric | Select-Object -First 1 | Get-NetIPAddress -AddressFamily IPv4 | Select-Object -First 1).IPAddress" 2^>nul`) do set "DETECTED_IP=%%I"

:ask_ip
set "SERVER_IP="
if not defined DETECTED_IP goto :ask_ip_manual
echo IP LAN cua may chu: %DETECTED_IP%
set /p "SERVER_IP=Nhan Enter de dung, hoac go IP khac: "
if not defined SERVER_IP set "SERVER_IP=%DETECTED_IP%"
goto :check_ip

:ask_ip_manual
set /p "SERVER_IP=Khong do duoc IP LAN. Go IP cua may chu (vi du 192.168.1.10): "

:check_ip
if not defined SERVER_IP goto :ask_ip
REM The typed text reaches PowerShell through the environment, so quotes or & in it cannot break this line.
powershell -NoProfile -Command "$ip = $env:SERVER_IP; if ($ip -match '^([0-9]{1,3}\.){3}[0-9]{1,3}$' -and -not ($ip.Split('.') | Where-Object { [int]$_ -gt 255 })) { exit 0 } else { exit 1 }"
if errorlevel 1 goto :bad_ip

if not exist "certificates\server\server.p12" goto :ask_password

REM Does the current certificate already list this IP in its SAN (extension 2.5.29.17)?
set "SAN_HAS_IP=no"
for /f "usebackq delims=" %%S in (`powershell -NoProfile -Command "try { $c = New-Object System.Security.Cryptography.X509Certificates.X509Certificate2 (Join-Path $PWD 'certificates\client\server.crt'); $e = $c.Extensions | Where-Object { $_.Oid.Value -eq '2.5.29.17' }; if ($e -and (($e.Format($false) -split '[^0-9.]+') -contains $env:SERVER_IP)) { 'yes' } else { 'no' } } catch { 'no' }" 2^>nul`) do set "SAN_HAS_IP=%%S"
if "%SAN_HAS_IP%"=="yes" goto :ask_regen_optional

echo Chung chi hien tai khong co IP %SERVER_IP%, can tao lai.
echo Tao lai se GHI DE chung chi cu va ban phai nhap lai mat khau moi.
set "CONFIRM="
set /p "CONFIRM=Tao lai chung chi? (Y/n): "
if /i not "%CONFIRM%"=="n" goto :ask_password
echo Giu chung chi cu: may client se khong ket noi duoc toi IP %SERVER_IP%.
goto :build

:ask_regen_optional
echo Da co certificates\server\server.p12 (co IP %SERVER_IP%). Tao lai se GHI DE chung chi cu va ban phai nhap lai mat khau moi.
set "CONFIRM="
set /p "CONFIRM=Tao lai chung chi? (y/N): "
if /i not "%CONFIRM%"=="y" goto :build

:ask_password
echo.
echo Dat mat khau keystore (it nhat 6 ky tu, khi nhap se khong hien ky tu). Hay nho mat khau nay.
powershell -NoProfile -ExecutionPolicy Bypass -Command "$s = Read-Host 'Mat khau keystore' -AsSecureString; $env:CHAT_CERT_PASSWORD = [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($s)); & ./scripts/gen-certs.ps1 -AddIp '%SERVER_IP%'"
if errorlevel 1 goto :fail

:build
echo.
echo Dang build jar...
call mvn -q package -DskipTests
if errorlevel 1 goto :fail

echo.
echo Xong. Gui 2 file nay cho tung may client (dat canh connect.bat trong zip repo):
echo   %~dp0target\secure-tcp-chat.jar
echo   %~dp0certificates\client\server.crt
echo IP may chu: %SERVER_IP% (may client go IP nay trong connect.bat)
echo Nho mo cong 5000 tren firewall may chu. Bay gio chay run-server.bat.
goto :done

:bad_ip
echo IP khong hop le. Go dang a.b.c.d, moi so tu 0 den 255 (vi du 192.168.1.10).
goto :ask_ip

:fail
echo.
echo Setup that bai, xem thong bao loi o tren.

:done
pause
