package com.prismarine.launcher;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.*;

import java.io.File;

import com.prismarine.launcher.auth.MsftAccountStore;
import com.prismarine.launcher.auth.LauncherManagedLogin;
import com.prismarine.launcher.auth.MsftAuthManager;
import com.prismarine.launcher.auth.MsftLoginActivity;
import com.prismarine.launcher.auth.XalExporter;
import com.prismarine.launcher.auth.XalNativeImporter;

public class LauncherActivity extends Activity {
    private static final int REQ_LOGIN = 1001;

    private TextView logView;
    private Button playBtn;
    private boolean mcInstalled;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Log.i("LauncherActivity.onCreate");
        MsftAuthManager.detectGameVersion(this);

        if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1);
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(48, 48, 48, 48);

        TextView info = new TextView(this);
        info.setTextSize(16);
        Button play = new Button(this);
        playBtn = play;
        play.setText("Mulai Minecraft");
        Button show = new Button(this);
        show.setText("Lihat log");
        Button copy = new Button(this);
        copy.setText("Salin log");
        logView = new TextView(this);
        logView.setTextSize(10);
        logView.setTypeface(android.graphics.Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);

        try {
            String v = getPackageManager().getPackageInfo(MinecraftLoader.MC_PKG, 0).versionName;
            info.setText("Minecraft terdeteksi: " + v + "\nProses: "
                    + (MinecraftLoader.processIs64() ? "64" : "32") + "-bit, ABI: " + MinecraftLoader.abi());
            Log.i("Minecraft terdeteksi: " + v);
            mcInstalled = true;
        } catch (Exception e) {
            info.setText("Minecraft asli belum terinstal.\nInstal dulu dari Play Store.");
            play.setEnabled(false);
            mcInstalled = false;
            Log.e("Minecraft tidak terinstal", e);
        }

        play.setOnClickListener(v -> {
            play.setEnabled(false);
            Toast.makeText(this, "Menyiapkan Minecraft...", Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                try {
                    // V0.0.102: akun launcher -> cache XAL (path dibaca Storage pengganti)
                    XalExporter.migrateOldCryptoPrefs(this);
                    MsftAuthManager.LaunchAccountState accountState;
                    try {
                        accountState = MsftAuthManager.prepareAccountForLaunch(this);
                    } catch (Throwable e) {
                        // V0.0.121: error akun = dialog yang jelas + jalan keluar (login ulang / main tanpa akun)
                        Log.e("Gagal menyiapkan akun", e);
                        showAccountError(play, MsftAuthManager.describeError(e));
                        return;
                    }
                    if (accountState == MsftAuthManager.LaunchAccountState.NO_ACCOUNT) {
                        runOnUiThread(() -> {
                            play.setEnabled(true);
                            new android.app.AlertDialog.Builder(this)
                                    .setTitle("Belum ada akun")
                                    .setMessage("Login Xbox di launcher, atau masuk game dan login di dalam game. Akun dari game akan disimpan otomatis ke launcher.")
                                    .setPositiveButton("Login di launcher", (d, w) ->
                                            startActivityForResult(new Intent(this, MsftLoginActivity.class), REQ_LOGIN))
                                    .setNegativeButton("Login via game", (d, w) -> launchGame(play, false))
                                    .setNeutralButton("Batal", null)
                                    .show();
                        });
                        return;
                    }
                    if (accountState == MsftAuthManager.LaunchAccountState.SIGNED_OUT_OFFLINE) {
                        runOnUiThread(() -> {
                            play.setEnabled(true);
                            new android.app.AlertDialog.Builder(this)
                                    .setTitle("Sesi akun tidak tersedia")
                                    .setMessage("Tidak ada koneksi dan sesi offline akun ini belum tersimpan. Sambungkan internet lalu coba lagi, atau buka game tanpa akun launcher dan login di dalam game.")
                                    .setPositiveButton("Main tanpa akun", (d, w) -> launchGame(play, false))
                                    .setNegativeButton("Batal", null)
                                    .show();
                        });
                        return;
                    }
                    launchGameNow(play, true);
                } catch (Throwable e) {
                    Log.e("Gagal menyiapkan Minecraft", e);
                    runOnUiThread(() -> {
                        play.setEnabled(true);
                        Toast.makeText(this, "Gagal: " + e.getMessage(), Toast.LENGTH_LONG).show();
                    });
                }
            }, "extract").start();
        });

        show.setOnClickListener(v -> {
            Log.dumpLogcat();
            logView.postDelayed(() -> logView.setText(Log.readForDisplay(30000)), 800);
        });

        copy.setOnClickListener(v -> {
            String text = Log.readForDisplay(60000);
            ((ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE))
                    .setPrimaryClip(ClipData.newPlainText("Prismarine log", text));
            Toast.makeText(this, "Log disalin (" + text.length() + " karakter)", Toast.LENGTH_SHORT).show();
        });

        // Tombol login akun Xbox
        Button loginBtn = new Button(this);
        MsftAccountStore.MsftAccount activeAccount = MsftAccountStore.getActive(this);
        if (activeAccount != null) {
            loginBtn.setText("Akun: " + MsftAccountStore.displayName(activeAccount));
        } else {
            loginBtn.setText("Login Xbox / Microsoft");
        }
        loginBtn.setOnClickListener(v -> showAccounts());

        root.addView(info);
        root.addView(play);
        root.addView(loginBtn);
        root.addView(show);
        root.addView(copy);
        root.addView(logView);

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);
    }

    /** Siapkan dan buka game di background thread. withAccount=false: game menangani login Xbox sendiri. */
    private void launchGame(Button play, boolean withAccount) {
        play.setEnabled(false);
        new Thread(() -> {
            try {
                launchGameNow(play, withAccount);
            } catch (Throwable e) {
                Log.e("Gagal menyiapkan Minecraft", e);
                runOnUiThread(() -> {
                    play.setEnabled(true);
                    Toast.makeText(this, "Gagal: " + e.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        }, "extract").start();
    }

    private void launchGameNow(Button play, boolean withAccount) throws Exception {
        MsftAccountStore.MsftAccount act = withAccount ? MsftAccountStore.getActive(this) : null;
        if (act != null && !act.nativeLogin) {
            try {
                XalExporter.exportActiveAccountOrThrow(this);
            } catch (Throwable e) {
                Log.e("Gagal mengekspor akun ke game", e);
                showAccountError(play, MsftAuthManager.describeError(e));
                return;
            }
            // Akun launcher aktif: game tidak perlu menampilkan login sendiri.
            LauncherManagedLogin.enable(this);
        } else {
            // Tanpa akun, atau akun hasil login game (V0.0.120): game memakai cache XAL aslinya sendiri.
            // Flag lama bisa masih true dari sesi sebelumnya, matikan.
            LauncherManagedLogin.disable(this);
        }
        // V0.0.121: "Login lewat game" ditandai supaya akun dari game diimpor walau masih ada akun launcher.
        if (withAccount) XalNativeImporter.clearPending(this);
        else XalNativeImporter.markPending(this);
        File dir = MinecraftLoader.extract(this);
        Log.i("extract OK -> " + dir);
        runOnUiThread(() -> {
            play.setEnabled(true);
            startActivity(new Intent(this, GameActivity.class).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        });
    }

    /** V0.0.121: kegagalan akun saat menyiapkan game: tampilkan sebabnya dan beri jalan keluar. */
    private void showAccountError(Button play, String message) {
        runOnUiThread(() -> {
            play.setEnabled(true);
            new android.app.AlertDialog.Builder(this)
                    .setTitle("Akun bermasalah")
                    .setMessage(message)
                    .setPositiveButton("Login ulang", (d, w) ->
                            startActivityForResult(new Intent(this, MsftLoginActivity.class), REQ_LOGIN))
                    .setNegativeButton("Main tanpa akun", (d, w) -> launchGame(play, false))
                    .setNeutralButton("Batal", null)
                    .show();
        });
    }

    /**
     * Akun yang login lewat game dibaca dari cache XAL native lalu disimpan ke launcher.
     * V0.0.121: jalan juga kalau masih ada akun launcher (setelah "Login lewat game"), dan kalau user
     * ganti akun di dalam game, akun launcher ikut diganti.
     */
    private void checkForNativeLogin() {
        MsftAccountStore.MsftAccount cur = MsftAccountStore.getActive(this);
        boolean hasData = XalNativeImporter.hasNativeLoginData(this);
        boolean pending = XalNativeImporter.isPending(this);

        if (cur != null && cur.nativeLogin) {
            if (!hasData) {
                // V0.0.120: user sign out di dalam game -> cache XAL hilang, samakan daftar akun launcher.
                try { MsftAccountStore.remove(this, cur.id); } catch (Throwable t) { Log.e("hapus akun game basi gagal", t); }
                recreate();
                return;
            }
            String gameUser = XalNativeImporter.currentUserId(this);
            if (!gameUser.isEmpty() && cur.msUserId != null && !gameUser.equals(cur.msUserId)) {
                // User login dengan akun lain di dalam game: cache XAL sekarang milik akun itu.
                importNativeAccount();
                return;
            }
            XalNativeImporter.clearPending(this);
            return;
        }
        if (!hasData) return;
        if (cur != null && !pending) return; // akun launcher aktif dan user tidak minta login via game
        importNativeAccount();
    }

    private void importNativeAccount() {
        XalNativeImporter.importAsync(this, new XalNativeImporter.Callback() {
            @Override public void onImported(MsftAccountStore.MsftAccount account) {
                runOnUiThread(() -> {
                    Toast.makeText(LauncherActivity.this, "Akun dari game disimpan: "
                            + MsftAccountStore.displayName(account), Toast.LENGTH_LONG).show();
                    recreate();
                });
            }

            @Override public void onError(String message) {
                runOnUiThread(() -> Toast.makeText(LauncherActivity.this,
                        "Gagal menyimpan akun dari game: " + message, Toast.LENGTH_LONG).show());
            }
        });
    }

    /** V0.0.121: buka game tanpa akun launcher supaya user login lewat tombol Sign in di dalam game. */
    private void startLoginViaGame() {
        if (!mcInstalled || playBtn == null) {
            Toast.makeText(this, "Minecraft asli belum terinstal.", Toast.LENGTH_LONG).show();
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("Login lewat game")
                .setMessage("Game dibuka tanpa akun launcher. Tekan Sign in di dalam game, login, lalu kembali ke launcher. Akunnya disimpan otomatis.")
                .setPositiveButton("Buka game", (d, w) -> launchGame(playBtn, false))
                .setNegativeButton("Batal", null)
                .show();
    }

    /** V0.0.101: kelola akun (pakai, hapus, tambah). V0.0.121: tambah baris aksi login + konfirmasi hapus. */
    private void showAccounts() {
        final java.util.List<MsftAccountStore.MsftAccount> accounts = MsftAccountStore.list(this);
        final int n = accounts.size();
        String[] names = new String[n + 2];
        int checked = 0;
        for (int i = 0; i < n; i++) {
            MsftAccountStore.MsftAccount a = accounts.get(i);
            names[i] = (a.active ? "\u2713 " : "") + MsftAccountStore.displayName(a)
                    + (a.nativeLogin ? "  (dari game)" : "");
            if (a.active) checked = i;
        }
        names[n] = "+ Login Microsoft (di launcher)";
        names[n + 1] = "+ Login lewat game";
        final int[] sel = {checked};
        new android.app.AlertDialog.Builder(this)
                .setTitle("Kelola akun")
                .setSingleChoiceItems(names, checked, (d, w) -> sel[0] = w)
                .setPositiveButton("OK", (d, w) -> {
                    int s = sel[0];
                    if (s == n) {
                        startActivityForResult(new Intent(this, MsftLoginActivity.class), REQ_LOGIN);
                    } else if (s == n + 1) {
                        startLoginViaGame();
                    } else {
                        useAccount(accounts.get(s));
                    }
                })
                .setNegativeButton("Hapus", (d, w) -> {
                    if (sel[0] >= n) {
                        Toast.makeText(this, "Pilih akun yang mau dihapus.", Toast.LENGTH_SHORT).show();
                    } else {
                        confirmRemove(accounts.get(sel[0]));
                    }
                })
                .setNeutralButton("Batal", null)
                .show();
    }

    private void useAccount(MsftAccountStore.MsftAccount account) {
        try {
            MsftAccountStore.setActive(this, account.id);
        } catch (Throwable t) {
            MsftAccountStore.MsftAccount now = MsftAccountStore.getActive(this);
            if (now != null && account.id.equals(now.id)) {
                // Akun sudah terpilih, hanya token-nya yang belum siap: disegarkan otomatis saat Mulai Minecraft.
                Toast.makeText(this, "Akun dipilih. Token disegarkan saat Mulai Minecraft.", Toast.LENGTH_LONG).show();
            } else {
                Toast.makeText(this, "Gagal: " + MsftAuthManager.describeError(t), Toast.LENGTH_LONG).show();
            }
        }
        recreate();
    }

    private void confirmRemove(MsftAccountStore.MsftAccount account) {
        String extra = account.nativeLogin
                ? "\n\nAkun ini login lewat game, jadi game juga akan keluar (sign out)." : "";
        new android.app.AlertDialog.Builder(this)
                .setTitle("Hapus akun?")
                .setMessage(MsftAccountStore.displayName(account) + extra)
                .setPositiveButton("Hapus", (d, w) -> {
                    try { MsftAccountStore.remove(this, account.id); }
                    catch (Throwable t) { Toast.makeText(this, "Gagal: " + MsftAuthManager.describeError(t), Toast.LENGTH_LONG).show(); }
                    recreate();
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_LOGIN) {
            // Refresh setelah login — restart activity
            recreate();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        Log.dumpLogcat();   // simpan logcat sesi sebelumnya (termasuk crash native)
        Log.dumpAppFiles(); // V0.0.83: daftar file XAL di filesDir + prefs
        checkForNativeLogin();
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        boolean ok = res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED;
        Log.refresh();
        Log.i("izin storage: " + (ok ? "diberikan" : "ditolak"));
    }
}
