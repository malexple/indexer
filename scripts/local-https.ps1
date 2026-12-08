<#
.SYNOPSIS
  Creates a self-signed certificate (PKCS12 keystore and PEM file) for running mcp-sql-service locally over HTTPS.
.PARAMETER Names
  Extra DNS names for the certificate (localhost and 127.0.0.1 are always included).
.PARAMETER Trust
  Add the certificate to the current user's trusted root store (Windows asks for confirmation).
.PARAMETER Force
  Create a new certificate even if one exists.
#>
param(
    [string[]]$Names = @(),
    [switch]$Trust,
    [switch]$Force
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$dir = Join-Path $root '.local-https'
$p12 = Join-Path $dir 'mcp-sql.p12'
$crt = Join-Path $dir 'mcp-sql.crt'
$passFile = Join-Path $dir 'keystore.pass'

if (-not (Get-Command keytool -ErrorAction SilentlyContinue)) {
    throw 'keytool not found; put the bin directory of the JDK on PATH'
}
New-Item -ItemType Directory -Force -Path $dir | Out-Null

if ((Test-Path $p12) -and -not $Force) {
    Write-Host "keystore exists: $p12 (use -Force to create a new one)"
} else {
    $bytes = New-Object byte[] 24
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    $password = [Convert]::ToBase64String($bytes) -replace '[^A-Za-z0-9]', ''
    Remove-Item $p12, $crt -ErrorAction SilentlyContinue
    $san = @('dns:localhost', 'ip:127.0.0.1') + ($Names | ForEach-Object { "dns:$_" })
    & keytool -genkeypair -alias mcp-sql -keyalg RSA -keysize 2048 -sigalg SHA256withRSA -validity 825 `
        -dname 'CN=localhost' -ext ('SAN=' + ($san -join ',')) -storetype PKCS12 -keystore $p12 `
        -storepass $password -keypass $password
    if ($LASTEXITCODE -ne 0) { throw "keytool -genkeypair failed ($LASTEXITCODE)" }
    & keytool -exportcert -rfc -alias mcp-sql -keystore $p12 -storepass $password -file $crt
    if ($LASTEXITCODE -ne 0) { throw "keytool -exportcert failed ($LASTEXITCODE)" }
    Set-Content -Path $passFile -Value $password -Encoding ASCII -NoNewline
    Write-Host "created: $p12 and $crt"
}

if ($Trust) {
    & certutil -user -addstore Root $crt
    if ($LASTEXITCODE -ne 0) { throw "certutil failed ($LASTEXITCODE)" }
}

Write-Host ''
Write-Host "certificate for clients: $crt"
Write-Host '  push:            java -jar Indexer.jar push --server https://localhost:8443 --cacert .local-https\mcp-sql.crt ...'
Write-Host '  Node-based apps: set NODE_EXTRA_CA_CERTS to the full path of the .crt before starting the app'
Write-Host '  Java clients:    -Djavax.net.ssl.trustStore with a store that contains the certificate'
Write-Host '  Windows store:   run this script with -Trust'
