#!/usr/bin/env bash
# Generates the RSA key pair auth-service uses to sign JWTs.
# Keys are written to .secrets/jwt/ at the repository root, which is git-ignored.
#
#   Usage:  ./scripts/generate-jwt-keys.sh [--force]
#
# Rotating the key invalidates every issued token: users must log in again.
# auth-service signs with the private key; every other service verifies with the public key.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT="$ROOT/.secrets/jwt"
PRIVATE="$OUT/private_pkcs8.pem"
PUBLIC="$OUT/public_pkcs8.pem"

if [[ -f "$PRIVATE" && "${1:-}" != "--force" ]]; then
  echo "Key already exists at $PRIVATE (use --force to replace it)." >&2
  exit 1
fi

mkdir -p "$OUT"
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 -out "$PRIVATE" 2>/dev/null
openssl pkey -in "$PRIVATE" -pubout -out "$PUBLIC"
chmod 600 "$PRIVATE" 2>/dev/null || true

echo "Wrote $PRIVATE"
echo "Wrote $PUBLIC"
echo "Set in auth-service/.env:   JWT_PRIVATE_KEY_PATH=file:../.secrets/jwt/private_pkcs8.pem"
echo "                            JWT_PUBLIC_KEY_PATH=file:../.secrets/jwt/public_pkcs8.pem"
echo "Set in broker-service/.env: JWT_PUBLIC_KEY_PATH=file:../.secrets/jwt/public_pkcs8.pem"
