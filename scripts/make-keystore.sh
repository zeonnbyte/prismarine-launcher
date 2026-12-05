#!/usr/bin/env bash
# Bikin keystore PKCS12 pakai openssl, CN = ZeonnByte. Jalankan SEKALI (Termux/Linux).
# Pakai: ./scripts/make-keystore.sh PASSWORD
set -euo pipefail
PASS="${1:?pakai: ./make-keystore.sh PASSWORD_KAMU}"
ALIAS="zeonnbyte"
OUT="$HOME/zeonnbyte-keystore"
mkdir -p "$OUT"; cd "$OUT"

openssl req -x509 -newkey rsa:4096 -sha256 -days 10000 -nodes \
  -keyout key.pem -out cert.pem \
  -subj "/CN=ZeonnByte/O=ZeonnByte/OU=ZeonnByte"

openssl pkcs12 -export -inkey key.pem -in cert.pem \
  -name "$ALIAS" -out zeonnbyte.p12 -passout "pass:$PASS"

base64 -w0 zeonnbyte.p12 > zeonnbyte.p12.base64
chmod 600 key.pem zeonnbyte.p12 zeonnbyte.p12.base64

echo
echo "File ada di: $OUT"
echo "Secrets yang harus diisi di GitHub:"
echo "  KEYSTORE_BASE64   = isi zeonnbyte.p12.base64"
echo "  KEYSTORE_PASSWORD = (password kamu)"
echo "  KEY_ALIAS         = $ALIAS"
echo "  KEY_PASSWORD      = (password kamu)"
echo "Backup folder ini di tempat aman. Kalau hilang, update APK tidak bisa menimpa versi lama."
