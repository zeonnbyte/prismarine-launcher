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

import com.prismarine.launcher.auth.GameAccount;

public class LauncherActivity extends Activity {
    private TextView logView;
    private Button playBtn;
    private Button accountBtn;
    private boolean mcInstalled;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Log.i("LauncherActivity.onCreate");
        // V0.0.122: buang sisa sistem login launcher lama (sekali saja)
        GameAccount.migrateToNativeLogin(this);
        GameAccount.resetXalOnce(this);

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

        // V0.0.122: tidak ada lagi login launcher. Game memakai login bawaan Minecraft (Sign in di game).
        play.setOnClickListener(v -> launchGame());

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

        // Akun = akun yang login di dalam game (sistem login bawaan Minecraft)
        accountBtn = new Button(this);
        accountBtn.setOnClickListener(v -> showAccount());
        refreshAccountButton();

        root.addView(info);
        root.addView(play);
        root.addView(accountBtn);
        root.addView(show);
        root.addView(copy);
        root.addView(logView);

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);
    }

    /** Siapkan dan buka game. Login Xbox ditangani game sendiri (login bawaan Minecraft). */
    private void launchGame() {
        if (!mcInstalled || playBtn == null) {
            Toast.makeText(this, "Minecraft asli belum terinstal.", Toast.LENGTH_LONG).show();
            return;
        }
        playBtn.setEnabled(false);
        Toast.makeText(this, "Menyiapkan Minecraft...", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                File dir = MinecraftLoader.extract(this);
                Log.i("extract OK -> " + dir);
                runOnUiThread(() -> {
                    playBtn.setEnabled(true);
                    startActivity(new Intent(this, GameActivity.class).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
                });
            } catch (Throwable e) {
                Log.e("Gagal menyiapkan Minecraft", e);
                runOnUiThread(() -> {
                    playBtn.setEnabled(true);
                    Toast.makeText(this, "Gagal: " + e.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        }, "extract").start();
    }

    private void refreshAccountButton() {
        if (accountBtn == null) return;
        GameAccount.Info acc = GameAccount.current(this);
        accountBtn.setText(acc != null ? "Akun: " + acc.displayName() : "Login Microsoft (lewat Minecraft)");
    }

    /** Menu akun. Semua login lewat layar Sign in bawaan Minecraft di dalam game. */
    private void showAccount() {
        GameAccount.Info acc = GameAccount.current(this);
        if (acc == null) {
            new android.app.AlertDialog.Builder(this)
                    .setTitle("Login Microsoft")
                    .setMessage("Login memakai sistem bawaan Minecraft. Game akan dibuka; tekan \"Sign in\" / \"Masuk\" "
                            + "di dalam game lalu login dengan akun Microsoft. Akunnya tersimpan otomatis.")
                    .setPositiveButton("Buka game", (d, w) -> launchGame())
                    .setNegativeButton("Batal", null)
                    .show();
            return;
        }
        String detail = acc.displayName() + (acc.xuid.isEmpty() ? "" : "\nXUID: " + acc.xuid)
                + "\n\nLogin lewat sistem bawaan Minecraft.";
        new android.app.AlertDialog.Builder(this)
                .setTitle("Akun Microsoft")
                .setMessage(detail)
                .setPositiveButton("Ganti akun", (d, w) -> confirmSignOut(true))
                .setNegativeButton("Keluar", (d, w) -> confirmSignOut(false))
                .setNeutralButton("Tutup", null)
                .show();
    }

    private void confirmSignOut(boolean thenLogin) {
        new android.app.AlertDialog.Builder(this)
                .setTitle(thenLogin ? "Ganti akun?" : "Keluar dari akun?")
                .setMessage(thenLogin
                        ? "Game ditutup (kalau sedang jalan), akun sekarang dikeluarkan, lalu game dibuka untuk login akun lain."
                        : "Game ditutup (kalau sedang jalan) dan akun dikeluarkan. Login lagi lewat tombol Sign in di game.")
                .setPositiveButton(thenLogin ? "Ganti" : "Keluar", (d, w) -> {
                    GameAccount.signOut(this);
                    refreshAccountButton();
                    // beri waktu proses game lama benar-benar mati sebelum dibuka lagi
                    if (thenLogin) playBtn.postDelayed(this::launchGame, 800);
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    @Override protected void onResume() {
        super.onResume();
        Log.dumpLogcat();   // simpan logcat sesi sebelumnya (termasuk crash native)
        Log.dumpAppFiles(); // V0.0.83: daftar file XAL di filesDir + prefs
        refreshAccountButton();
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        boolean ok = res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED;
        Log.refresh();
        Log.i("izin storage: " + (ok ? "diberikan" : "ditolak"));
    }
}
