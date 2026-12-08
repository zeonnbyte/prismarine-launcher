# Prismarine Launcher V0.0.125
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
Hasil build otomatis muncul di tab Releases (tag V0.0.30).

## V0.0.125: status jaringan XAL dicatat terus
Native XAL/libHttpClient tidak menulis apa pun ke logcat, jadi sebab "Failed to login (Mooshroom)" tidak pernah terlihat.
`NetDiag` sekarang mencatat sejak proses game start (tiap 3 detik selama 90 detik pertama, lalu tiap 15 detik): jaringan aktif,
validated, DNS server, Private DNS, resolve 6 host login/Xbox, dan HTTPS ke user.auth.xboxlive.com tiap 30 detik.
Baris `netWatch` masuk ke game-*.log dan xal-live.log.

## V0.0.124: reset XAL bersih
- Sekali saat update: hapus semua `files/Xal.*` dan kunci perangkat `com.microsoft.xal.crypto` sisa versi lama (cache palsu V0.0.100-V0.0.121 tidak cocok dengan kunci asli -> Mooshroom). Setelah itu Sign in di dalam game seperti biasa.

## V0.0.123: XAL asli Minecraft + game tidak crash
- `Storage`, `Ecdsa`, `EccPubKey`, `ShaHasher` versi launcher dihapus. Class ini menimpa class XAL asli di dex Minecraft (launcher dimuat duluan), dan di 1.26.66.1 XAL native tidak pernah memanggilnya sama sekali -> "We could not sign in to your Microsoft account". Sekarang dipakai class asli dari Minecraft.
- `BrowserSelector` pengganti tetap ada (paksa WebView dalam proses supaya redirect login tidak nyasar ke Minecraft asli).
- Game tidak lagi mati ~25 detik setelah dibuka karena `Firebase Messaging component is not present` (thread token notifikasi dibiarkan mati).
- xalDiag mencatat asal classloader + daftar method class XAL yang dipakai game.

## V0.0.122: login pakai sistem bawaan Minecraft
- Login launcher sendiri (MinecraftAuth, WebView, Device Code, cache XAL palsu) dibuang. Satu-satunya login = tombol Sign in bawaan Minecraft di dalam game launcher, persis seperti Minecraft asli.
- `Storage.getStoragePath` dan `Ecdsa` sama dengan aslinya: cache di `files/Xal.*` + prefs `com.microsoft.xal.crypto`, tanpa mode takeover.
- Tombol akun di launcher hanya menampilkan gamertag dari cache login game, dengan pilihan Ganti akun / Keluar (game ditutup dulu supaya cache tidak ditulis ulang).
- Mulai Minecraft langsung membuka game, tanpa dialog akun.
- Migrasi sekali: sisa login launcher lama (`files/xal/`, prefs `org.prismarine.xal.crypto`, flag `launcherManagedMcLoginEnabled`) dihapus. Login yang sudah ada di game tetap dipakai.

## V0.0.121: perbaikan akun (launcher + game)
- Tanpa akun dan tanpa internet, tombol Mulai Minecraft tidak lagi memblokir; ditawari login via game.
- Error akun saat Mulai Minecraft tampil sebagai dialog jelas (Login ulang / Main tanpa akun), bukan toast mentah.
- Menu Kelola akun: baris "Login lewat game", konfirmasi sebelum hapus, nama akun tidak pernah "null".
- "Login lewat game" kini diimpor ke launcher walau masih ada akun launcher aktif; ganti akun di dalam game ikut mengganti akun launcher.
- Game hanya punya satu cache XAL, jadi akun hasil login game yang lama dibuang saat akun game baru diimpor.
- Login WebView: kode otorisasi tidak diproses dua kali, cookie dibersihkan agar bisa tambah akun lain, Back mundur dulu, error dari Microsoft ditampilkan.
- Login Device Code: tombol "Buka di browser".
- Versi game untuk request sertifikat Bedrock diambil dari Minecraft yang terinstal.
- Pesan error akun diindonesiakan.

## V0.0.120: perbaikan sistem Xbox
- Ecdsa disamakan dengan Ecdsa asli Minecraft (provider SpongyCastle "SC" tidak ada di dex MC, hack-nya dibuang; Conscrypt hanya SDK < 29).
- Login Microsoft di game selalu lewat WebView dalam proses (BrowserSelector pengganti), tidak lagi lewat Chrome Custom Tabs yang redirect-nya bisa nyasar ke Minecraft asli.
- WebView proses game memakai data dir terpisah (cegah crash WebView dua proses).
- Akun hasil login di game tidak lagi di-login ulang/dipalsukan: cache XAL game dibiarkan, launcher hanya mencatat gamertag.
- Conscrypt tidak dipasang paksa lagi sebelum game.

## V0.0.101: perbaiki layar login nyangkut
Setelah Authorized, akun disimpan tanpa refresh ulang semua token, error tampil sebagai dialog, dan tombol akun membuka menu Kelola akun. Cache XAL tidak lagi dipalsukan.

## V0.0.100: login native XAL
Token Xbox tidak lagi diekspor. Cache palsu dibersihkan sekali, login lewat tombol Sign in di dalam Minecraft.

## V0.0.30: spoof signature PackageManager
Ditambahkan `spoofPm()` di MinecraftLoader.java — proxy `PackageManager` yang
di-inject ke `spyContext()`. Sekarang setiap kali pairip memanggil
`getPackageInfo(MC_PKG, GET_SIGNATURES / GET_SIGNING_CERTIFICATES)`, launcher
mengembalikan signature dari Minecraft asli (bukan signature keystore launcher
sendiri). `getInstallerPackageName(MC_PKG)` juga di-spoof ke
`"com.android.vending"`.

Root cause sebelumnya: pairip baca signature launcher (keystore beda) →
trigger license check ke Play Store → timeout 30 detik → load libminecraftpe
→ pairip native crash SIGSEGV di strlen (libpairipcore.so).

## V0.0.23: diagnosa redirect Play Store
Ditambahkan `spyContext()` di MinecraftLoader.java yang membungkus `mcCtx`
sebelum dikasih ke `com.pairip.application.Application.attachBaseContext()`
dan ke `VMRunner.setContext()`. Setiap panggilan `startActivity` /
`startActivity(opts)` / `startService` dari context itu akan DICATAT ke log
(dengan stack trace pemanggil) TAPI TIDAK diteruskan (tidak benar-benar
membuka Play Store).

## Log (debug crash)
Launcher menulis log ke:
- Logcat (console), tag `PrismarineLauncher`
- `Download/Prismarine Launcher/logs/` (butuh izin storage): `launcher-*.log`, `game-*.log`, `logcat-last.log`, `crash-last.log` (ringkasan crash native)
- Cadangan: `Android/data/com.prismarine.launcher/files/logs/`

Di Termux:
```
ls -t ~/storage/downloads/"Prismarine Launcher"/logs | head
tail -n 80 ~/storage/downloads/"Prismarine Launcher"/logs/game-*.log
```
