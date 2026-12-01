<#
.SYNOPSIS
  Publishes server.json to the official MCP Registry (registry.modelcontextprotocol.io) with mcp-publisher.
.PARAMETER Login
  Run "mcp-publisher login github" first (the name io.github.malexple/* needs GitHub authentication).
.PARAMETER DryRun
  Run the checks only, publish nothing.
.PARAMETER Force
  Publish even if the registry already seems to list this version.
.EXAMPLE
  .\scripts\publish-registry.ps1 -Login
#>
param(
    [switch]$Login,
    [switch]$DryRun,
    [switch]$Force
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$serverFile = Join-Path $root 'server.json'
$propsFile = Join-Path $root 'gradle.properties'

$line = Get-Content $propsFile | Where-Object { $_ -match '^\s*version\s*=' } | Select-Object -First 1
if (-not $line) { throw 'gradle.properties has no version line' }
$gradleVersion = ($line -split '=', 2)[1].Trim()

$server = Get-Content $serverFile -Raw -Encoding UTF8 | ConvertFrom-Json
if ($server.version -ne $gradleVersion) {
    throw "server.json version '$($server.version)' differs from gradle.properties '$gradleVersion'; make them equal first"
}
Write-Host "server: $($server.name) version $($server.version)"

if (-not (Get-Command mcp-publisher -ErrorAction SilentlyContinue)) {
    throw 'mcp-publisher is not on PATH; install it from https://github.com/modelcontextprotocol/registry/releases (see the registry quickstart)'
}

function Get-Listing {
    $url = 'https://registry.modelcontextprotocol.io/v0/servers?search=' + [uri]::EscapeDataString($server.name)
    try {
        return (Invoke-WebRequest -UseBasicParsing -Uri $url -TimeoutSec 30).Content
    } catch {
        Write-Warning "registry lookup failed: $($_.Exception.Message)"
        return $null
    }
}

$pattern = '"version"\s*:\s*"' + [regex]::Escape($server.version) + '"'
$before = Get-Listing
if ($before -and $before.Contains($server.name) -and ($before -match $pattern)) {
    $message = "the registry already seems to list $($server.name) $($server.version); a version can be published only once"
    if ($Force) { Write-Warning $message } else { throw "$message (use -Force to try anyway)" }
}

if ($DryRun) {
    Write-Host 'dry run: checks passed, nothing published'
    exit 0
}

if ($Login) {
    & mcp-publisher login github
    if ($LASTEXITCODE -ne 0) { throw "mcp-publisher login failed ($LASTEXITCODE)" }
}

& mcp-publisher publish $serverFile
if ($LASTEXITCODE -ne 0) { throw "mcp-publisher publish failed ($LASTEXITCODE); run with -Login if the session expired" }

$after = Get-Listing
if ($after -and ($after -match $pattern)) {
    Write-Host "published: the registry lists version $($server.version)"
} else {
    Write-Warning 'published, but the version is not visible in the search yet; check again in a minute'
}
