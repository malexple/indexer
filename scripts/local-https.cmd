@echo off
rem Creates a self-signed certificate (PKCS12 keystore and PEM file) for running mcp-sql-service locally over HTTPS.
rem Works without PowerShell. Needs keytool and java from the JDK on PATH.
rem Usage: scripts\local-https.cmd [/force] [/trust] [/names name1,name2]
setlocal EnableExtensions EnableDelayedExpansion

set "FORCE=0"
set "TRUST=0"
set "NAMES="
:args
if "%~1"=="" goto argsdone
if /i "%~1"=="/force" set "FORCE=1"
if /i "%~1"=="/trust" set "TRUST=1"
if /i "%~1"=="/names" (
    set "NAMES=%~2"
    shift
)
shift
goto args
:argsdone

for %%I in ("%~dp0..") do set "ROOT=%%~fI"
set "DIR=%ROOT%\.local-https"
set "P12=%DIR%\mcp-sql.p12"
set "CRT=%DIR%\mcp-sql.crt"
set "PASSFILE=%DIR%\keystore.pass"

where keytool >nul 2>&1
if errorlevel 1 (
    echo keytool not found; put the bin directory of the JDK on PATH
    exit /b 1
)
if not exist "%DIR%" mkdir "%DIR%"

> "%DIR%\Token.java" echo public class Token { public static void main(String[] a) { var b = new byte[32]; new java.security.SecureRandom().nextBytes(b); System.out.print(a[0] + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(b)); } }

if exist "%P12%" if "%FORCE%"=="0" (
    echo keystore exists: %P12% ^(use /force to create a new one^)
    goto trust
)

for /f "usebackq delims=" %%K in (`java "%DIR%\Token.java" p`) do set "PASS=%%K"
if not defined PASS (
    echo cannot generate a password: java did not start
    exit /b 1
)
if exist "%P12%" del "%P12%"
if exist "%CRT%" del "%CRT%"
set "SAN=dns:localhost,ip:127.0.0.1"
if defined NAMES (
    for %%N in (%NAMES%) do set "SAN=!SAN!,dns:%%N"
)
keytool -genkeypair -alias mcp-sql -keyalg RSA -keysize 2048 -sigalg SHA256withRSA -validity 825 -dname "CN=localhost" -ext "SAN=%SAN%" -storetype PKCS12 -keystore "%P12%" -storepass "%PASS%" -keypass "%PASS%"
if errorlevel 1 exit /b 1
keytool -exportcert -rfc -alias mcp-sql -keystore "%P12%" -storepass "%PASS%" -file "%CRT%"
if errorlevel 1 exit /b 1
> "%PASSFILE%" <nul set /p "=%PASS%"
echo created: %P12% and %CRT%

:trust
if "%TRUST%"=="1" (
    certutil -user -addstore Root "%CRT%"
    if errorlevel 1 exit /b 1
)
echo.
echo certificate for clients: %CRT%
echo   push:            java -jar Indexer.jar push --server https://localhost:8443 --cacert .local-https\mcp-sql.crt ...
echo   Node-based apps: set NODE_EXTRA_CA_CERTS to the full path of the .crt before starting the app
echo   Java clients:    -Djavax.net.ssl.trustStore with a store that contains the certificate
echo   Windows store:   run this script with /trust
endlocal
exit /b 0
