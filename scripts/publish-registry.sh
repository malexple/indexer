#!/usr/bin/env bash
# Publishes server.json to the official MCP Registry (registry.modelcontextprotocol.io) with mcp-publisher.
# Usage: scripts/publish-registry.sh [--login] [--dry-run] [--force]
#   --login    run "mcp-publisher login github" first (the name io.github.malexple/* needs GitHub authentication)
#   --dry-run  run the checks only, publish nothing
#   --force    publish even if the registry already seems to list this version
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
login=0
dry=0
force=0
for arg in "$@"; do
  case "$arg" in
    --login) login=1 ;;
    --dry-run) dry=1 ;;
    --force) force=1 ;;
    *) echo "unknown option: $arg" >&2; exit 1 ;;
  esac
done

gradle_version="$(grep -E '^[[:space:]]*version[[:space:]]*=' "$root/gradle.properties" | head -1 | cut -d= -f2 | tr -d '[:space:]')"
server_version="$(sed -n 's/.*"version"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' "$root/server.json" | head -1)"
server_name="$(sed -n 's/.*"name"[[:space:]]*:[[:space:]]*"\(io\.[^"]*\)".*/\1/p' "$root/server.json" | head -1)"

[ -n "$gradle_version" ] || { echo "gradle.properties has no version line" >&2; exit 1; }
[ -n "$server_name" ] || { echo "server.json has no name" >&2; exit 1; }
if [ "$server_version" != "$gradle_version" ]; then
  echo "server.json version '$server_version' differs from gradle.properties '$gradle_version'; make them equal first" >&2
  exit 1
fi
echo "server: $server_name version $server_version"

command -v mcp-publisher >/dev/null 2>&1 || {
  echo "mcp-publisher is not on PATH; install it from https://github.com/modelcontextprotocol/registry/releases (see the registry quickstart)" >&2
  exit 1
}

listing() {
  curl -fsS --max-time 30 "https://registry.modelcontextprotocol.io/v0/servers?search=${server_name//\//%2F}" 2>/dev/null || true
}

version_pattern="\"version\"[[:space:]]*:[[:space:]]*\"${server_version}\""
before="$(listing)"
if grep -qF "$server_name" <<<"$before" && grep -qE "$version_pattern" <<<"$before"; then
  message="the registry already seems to list $server_name $server_version; a version can be published only once"
  if [ "$force" = 1 ]; then
    echo "warning: $message" >&2
  else
    echo "$message (use --force to try anyway)" >&2
    exit 1
  fi
fi

if [ "$dry" = 1 ]; then
  echo "dry run: checks passed, nothing published"
  exit 0
fi

if [ "$login" = 1 ]; then
  mcp-publisher login github
fi

mcp-publisher publish "$root/server.json"

after="$(listing)"
if grep -qE "$version_pattern" <<<"$after"; then
  echo "published: the registry lists version $server_version"
else
  echo "warning: published, but the version is not visible in the search yet; check again in a minute" >&2
fi
