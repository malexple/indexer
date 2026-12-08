<#
.SYNOPSIS
  Starts mcp-sql-service from build\libs\app.jar over HTTPS (profile "https"), single-user mode with static keys.
.PARAMETER Port
  HTTPS port, default 8443.
.PARAMETER Data
  Directory for the databases; default: data-local under the repository root.
.EXAMPLE
  .\gradlew :mcp-sql-service:bootJar
  .\scripts\local-https.ps1
  .\scripts\run-local-https.ps1
#>
param(
    [int]$Port = 8443,
    [string]$Data = ''
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$dir = Join-Path $root '.local-https'
$p12 = Join-Path $dir 'mcp-sql.p12'
$passFile = Join-Path $dir 'keystore.pass'
$jar = Join-Path $root 'mcp-sql-service\build\libs\app.jar'

if (-not (Test-Path $p12)) { throw 'no certificate yet: run .\scripts\local-https.ps1 first' }
if (-not (Test-Path $jar)) { throw 'no jar yet: run .\gradlew :mcp-sql-service:bootJar' }

function Get-LocalKey([string]$file, [string]$prefix) {
    $path = Join-Path $dir $file
    if (-not (Test-Path $path)) {
        $bytes = New-Object byte[] 32
        [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
        $token = [Convert]::ToBase64String($bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_')
        Set-Content -Path $path -Value ($prefix + $token) -Encoding ASCII -NoNewline
    }
    return (Get-Content $path -Raw).Trim()
}

if (-not $env:MCPSQL_READ_KEY) { $env:MCPSQL_READ_KEY = Get-LocalKey 'read.key' 'mcp_r_' }
if (-not $env:MCPSQL_WRITE_KEY) { $env:MCPSQL_WRITE_KEY = Get-LocalKey 'write.key' 'mcp_w_' }
if ($Data) { $env:MCPSQL_DATA_DIR = $Data }
elseif (-not $env:MCPSQL_DATA_DIR) { $env:MCPSQL_DATA_DIR = Join-Path $root 'data-local' }

$env:MCPSQL_SSL_KEYSTORE = ([Uri]$p12).AbsoluteUri
$env:MCPSQL_SSL_KEYSTORE_PASSWORD = (Get-Content $passFile -Raw).Trim()
$env:MCPSQL_PORT = "$Port"

Write-Host "MCP address: https://localhost:$Port/mcp/{workspace}"
Write-Host "read key:    $($env:MCPSQL_READ_KEY)"
Write-Host "write key:   $($env:MCPSQL_WRITE_KEY)   (keys are kept in $dir)"
& java -jar $jar --spring.profiles.active=https
