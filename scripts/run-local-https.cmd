@echo off
rem Starts mcp-sql-service from build\libs\app.jar over HTTPS (profile "https"), single-user mode with static keys.
rem Works without PowerShell. Usage: scripts\run-local-https.cmd [port]   (the repository path must not contain spaces)
setlocal EnableExtensions EnableDelayedExpansion

for %%I in ("%~dp0..") do set "ROOT=%%~fI"
set "DIR=%ROOT%\.local-https"
set "P12=%DIR%\mcp-sql.p12"
set "JAR=%ROOT%\mcp-sql-service\build\libs\app.jar"
set "PORT=%~1"
if "%PORT%"=="" set "PORT=8443"

if not exist "%P12%" (
    echo no certificate yet: run scripts\local-https.cmd first
    exit /b 1
)
if not exist "%JAR%" (
    echo no jar yet: run gradlew.bat :mcp-sql-service:bootJar
    exit /b 1
)
if not exist "%DIR%\Token.java" call :maketoken

call :ensurekey read.key mcp_r_ MCPSQL_READ_KEY
call :ensurekey write.key mcp_w_ MCPSQL_WRITE_KEY
if not defined MCPSQL_DATA_DIR set "MCPSQL_DATA_DIR=%ROOT%\data-local"
set /p MCPSQL_SSL_KEYSTORE_PASSWORD=<"%DIR%\keystore.pass"
set "KS=%P12:\=/%"
set "MCPSQL_SSL_KEYSTORE=file:///%KS%"
set "MCPSQL_PORT=%PORT%"

echo MCP address: https://localhost:%PORT%/mcp/{workspace}
echo read key:    %MCPSQL_READ_KEY%
echo write key:   %MCPSQL_WRITE_KEY%
echo (keys are kept in %DIR%)
java -jar "%JAR%" --spring.profiles.active=https
endlocal
exit /b 0

:maketoken
> "%DIR%\Token.java" echo public class Token { public static void main(String[] a) { var b = new byte[32]; new java.security.SecureRandom().nextBytes(b); System.out.print(a[0] + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(b)); } }
exit /b 0

:ensurekey
if defined %3 exit /b 0
if not exist "%DIR%\%~1" (
    for /f "usebackq delims=" %%K in (`java "%DIR%\Token.java" %~2`) do >"%DIR%\%~1" <nul set /p "=%%K"
)
set /p %3=<"%DIR%\%~1"
exit /b 0
