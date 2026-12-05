# Prismarine Launcher V0.0.1
Launcher Minecraft Bedrock (sertifikat CN=ZeonnByte) yang memakai libminecraftpe.so dari Minecraft asli di HP (tanpa bundel lib sendiri).

1. `./scripts/make-keystore.sh PASSWORD` -> bikin keystore (CN=ZeonnByte)
2. GitHub repo > Settings > Secrets: KEYSTORE_BASE64, KEYSTORE_PASSWORD, KEY_ALIAS, KEY_PASSWORD
3. Push ke `main` -> Actions build APK -> ambil di Artifacts
32-bit: butuh Minecraft yang punya lib armeabi-v7a.

## Setup di Termux
```
pkg update && pkg install openssl-tool git gh
bash scripts/make-keystore.sh PASSWORD_KAMU
gh auth login
cd ~/zeonnbyte-keystore
gh secret set KEYSTORE_BASE64   -R USER/REPO < zeonnbyte.p12.base64
gh secret set KEYSTORE_PASSWORD -R USER/REPO -b "PASSWORD_KAMU"
gh secret set KEY_ALIAS         -R USER/REPO -b "zeonnbyte"
gh secret set KEY_PASSWORD      -R USER/REPO -b "PASSWORD_KAMU"
```
Hasil build otomatis muncul di tab Releases (tag V0.0.1).
