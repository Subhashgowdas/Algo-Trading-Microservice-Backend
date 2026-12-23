#!/usr/bin/env bash
# Builds every backend module in dependency order (Git Bash / Linux / macOS):
#   1. common-cache-infrastructure  -> installed to ~/.m2
#   2. algotrade-security-starter   -> installed to ~/.m2
#   3. algotrade-email-starter      -> installed to ~/.m2
#   4. auth-service, broker-service, order-service, market-data-service -> runnable jars in <service>/target/
#
# Usage: scripts/build-all.sh [--skip-tests]
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
MVNW="$ROOT/auth-service/mvnw"   # common-cache has no wrapper of its own; reuse this one

ARGS=(-q)
if [[ "${1:-}" == "--skip-tests" ]]; then
  ARGS+=(-DskipTests)
fi

step() { echo; echo "==> $1"; }

step "common-cache-infrastructure (install)"
"$MVNW" "${ARGS[@]}" -f "$ROOT/common-cache-infrastructure/pom.xml" install

step "algotrade-security-starter (install)"
"$ROOT/algotrade-security-starter/mvnw" "${ARGS[@]}" -f "$ROOT/algotrade-security-starter/pom.xml" install

step "algotrade-email-starter (install)"
"$ROOT/algotrade-email-starter/mvnw" "${ARGS[@]}" -f "$ROOT/algotrade-email-starter/pom.xml" install

step "auth-service (package)"
"$ROOT/auth-service/mvnw" "${ARGS[@]}" -f "$ROOT/auth-service/pom.xml" package

step "broker-service (package)"
"$ROOT/broker-service/mvnw" "${ARGS[@]}" -f "$ROOT/broker-service/pom.xml" package

step "order-service (package)"
"$ROOT/order-service/mvnw" "${ARGS[@]}" -f "$ROOT/order-service/pom.xml" package

step "market-data-service (package)"
"$ROOT/market-data-service/mvnw" "${ARGS[@]}" -f "$ROOT/market-data-service/pom.xml" package

echo
echo "Done. Jars:"
ls -1 "$ROOT"/auth-service/target/*.jar "$ROOT"/broker-service/target/*.jar "$ROOT"/order-service/target/*.jar "$ROOT"/market-data-service/target/*.jar | grep -v '\.original$'
