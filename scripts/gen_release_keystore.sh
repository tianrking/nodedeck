#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
KEYSTORE_PATH="${1:-$ROOT_DIR/nodedeck-upload.jks}"
ALIAS="${2:-nodedeck}"
PROPS_PATH="$ROOT_DIR/keystore.properties"

if [[ -f "$KEYSTORE_PATH" ]]; then
  echo "Keystore already exists: $KEYSTORE_PATH"
  exit 1
fi

read -rsp "Enter keystore password (min 6 chars): " STORE_PASS; echo
read -rsp "Confirm keystore password: " STORE_PASS_CONFIRM; echo
if [[ "$STORE_PASS" != "$STORE_PASS_CONFIRM" ]]; then
  echo "Passwords do not match."
  exit 1
fi

keytool -genkeypair -v \
  -keystore "$KEYSTORE_PATH" \
  -storetype JKS \
  -keyalg RSA \
  -keysize 4096 \
  -validity 10000 \
  -alias "$ALIAS" \
  -storepass "$STORE_PASS" \
  -keypass "$STORE_PASS" \
  -dname "CN=NodeDeck, OU=Robotics, O=w0x7ce, C=EU"

cat > "$PROPS_PATH" <<EOF
storeFile=$KEYSTORE_PATH
storePassword=$STORE_PASS
keyAlias=$ALIAS
keyPassword=$STORE_PASS
EOF

chmod 600 "$KEYSTORE_PATH" "$PROPS_PATH"
echo "Generated upload keystore: $KEYSTORE_PATH"
echo "Wrote gitignored signing config: $PROPS_PATH"
