#!/usr/bin/env bash
# Generates the RSA key auth-service signs access tokens with.
# Keys are written to .secrets/jwt/ at the repository root, which is git-ignored.
#
#   ./scripts/generate-jwt-keys.sh            first key
#   ./scripts/generate-jwt-keys.sh --rotate   new key; the old public key stays published
#
# Other services need no key file: they fetch auth-service's public keys from
# /.well-known/jwks.json and pick up a new key by itself.
#
# Rotation without logging anyone out:
#   1. run with --rotate, set the JWT_PREVIOUS_PUBLIC_KEY_PATHS it prints, restart auth-service;
#   2. after the access-token lifetime (15 minutes), remove that line and restart again.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT="$ROOT/.secrets/jwt"
PRIVATE="$OUT/private_pkcs8.pem"
PUBLIC="$OUT/public_pkcs8.pem"
PREVIOUS="$OUT/previous_public_pkcs8.pem"

case "${1:-}" in
  --rotate)
    [[ -f "$PRIVATE" ]] || { echo "No key at $PRIVATE to rotate; run without --rotate first." >&2; exit 1; }
    openssl pkey -in "$PRIVATE" -pubout -out "$PREVIOUS"
    ;;
  "")
    if [[ -f "$PRIVATE" ]]; then
      echo "Key already exists at $PRIVATE (use --rotate to replace it)." >&2
      exit 1
    fi
    ;;
  *) echo "Usage: $0 [--rotate]" >&2; exit 2 ;;
esac

mkdir -p "$OUT"
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 -out "$PRIVATE.new" 2>/dev/null
mv "$PRIVATE.new" "$PRIVATE"
openssl pkey -in "$PRIVATE" -pubout -out "$PUBLIC"
chmod 600 "$PRIVATE" 2>/dev/null || true

echo "Wrote $PRIVATE"
echo "auth-service/.env:  JWT_PRIVATE_KEY_PATH=file:../.secrets/jwt/private_pkcs8.pem"
if [[ "${1:-}" == "--rotate" ]]; then
  echo "and, until the old tokens expire (15 minutes after the restart):"
  echo "                    JWT_PREVIOUS_PUBLIC_KEY_PATHS=file:../.secrets/jwt/previous_public_pkcs8.pem"
fi
