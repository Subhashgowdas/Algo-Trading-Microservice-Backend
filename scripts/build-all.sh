#!/usr/bin/env bash
# Builds every backend module (Git Bash / Linux / macOS): first the shared libraries, installed to ~/.m2 in
# this order, then the services, each to a runnable jar in <service>/target/.
#
# Usage: scripts/build-all.sh [--skip-tests]
set -euo pipefail

LIBRARIES=(common-cache-infrastructure algotrade-security-starter algotrade-email-starter)
SERVICES=(auth-service broker-service order-service market-data-service execution-gateway notification-service news-service)

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ARGS=(-q)
[[ "${1:-}" == "--skip-tests" ]] && ARGS+=(-DskipTests)

build() { # <module> <goal>
  echo; echo "==> $1 ($2)"
  local wrapper="$ROOT/$1/mvnw"
  [[ -f "$wrapper" ]] || wrapper="$ROOT/auth-service/mvnw"   # common-cache has no wrapper of its own
  "$wrapper" "${ARGS[@]}" -f "$ROOT/$1/pom.xml" "$2"
}

for module in "${LIBRARIES[@]}"; do build "$module" install; done
for module in "${SERVICES[@]}"; do build "$module" package; done

echo; echo "Done. Jars:"
for module in "${SERVICES[@]}"; do ls -1 "$ROOT/$module"/target/*.jar; done
