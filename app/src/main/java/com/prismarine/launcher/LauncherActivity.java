package com.prismarine.launcher;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.*;

import java.io.File;

import com.prismarine.launcher.auth.MsftAccountStore;
import com.prismarine.launcher.auth.LauncherManagedLogin;
import com.prismarine.launcher.auth.XalMirror;
import com.prismarine.launcher.auth.MsftAuthManager;
import com.prismarine.launcher.auth.MsftLoginActivity;
import com.prismarine.launcher.auth.XalExporter;

public class LauncherActivity extends Activity {
    private TextView logView;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Log.i("LauncherActivity.onCreate");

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
        } catch (Exception e) {
            info.setText("Minecraft asli belum terinstal.\nInstal dulu dari Play Store.");
            play.setEnabled(false);
            Log.e("Minecraft tidak terinstal", e);
        }

        play.setOnClickListener(v -> {
            play.setEnabled(false);
            Toast.makeText(this, "Menyiapkan Minecraft...", Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                try {
                    // V0.0.102: akun launcher -> cache XAL (path dibaca Storage pengganti)
                    XalExporter.migrateOldCryptoPrefs(this);
                    MsftAuthManager.LaunchAccountState accountState =
                            MsftAuthManager.prepareAccountForLaunch(this);
                    if (accountState == MsftAuthManager.LaunchAccountState.NO_ACCOUNT) {
                        runOnUiThread(() -> {
                            play.setEnabled(true);
                            startActivityForResult(new Intent(this, com.prismarine.launcher.auth.MsftLoginActivity.class), 1001);
                        });
                        return;
                    }
                    if (accountState == MsftAuthManager.LaunchAccountState.SIGNED_OUT_OFFLINE) {
                        runOnUiThread(() -> {
                            play.setEnabled(true);
                            Toast.makeText(this, "Tidak ada koneksi dan sesi offline tidak tersedia. Login dulu.", Toast.LENGTH_LONG).show();
                        });
                        return;
                    }
                    MsftAccountStore.MsftAccount act = MsftAccountStore.getActive(this);
                    if (act != null) XalExporter.exportActiveAccountOrThrow(this);
                    File dir = MinecraftLoader.extract(this);
                    Log.i("extract OK -> " + dir);
                    runOnUiThread(() -> {
                        play.setEnabled(true);
                        com.prismarine.launcher.Log.i("XAL path: " + new File(getFilesDir(), "xal").getAbsolutePath() + " exists=" + new File(getFilesDir(), "xal").exists());
                        startActivity(new Intent(this, GameActivity.class).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
                    });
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
            loginBtn.setText("Akun: " + (activeAccount.xboxGamertag != null
                    ? activeAccount.xboxGamertag : activeAccount.minecraftUsername));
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

    /** V0.0.101: kelola akun (pakai, hapus, tambah). */
    private void showAccounts() {
        final java.util.List<MsftAccountStore.MsftAccount> accounts = MsftAccountStore.list(this);
        if (accounts.isEmpty()) {
            startActivityForResult(new Intent(this, MsftLoginActivity.class), 1001);
            return;
        }
        String[] names = new String[accounts.size()];
        int checked = 0;
        for (int i = 0; i < names.length; i++) {
            MsftAccountStore.MsftAccount a = accounts.get(i);
            String n = a.xboxGamertag != null ? a.xboxGamertag : a.minecraftUsername;
            names[i] = (a.active ? "\u2713 " : "") + n;
            if (a.active) checked = i;
        }
        final int[] sel = {checked};
        new android.app.AlertDialog.Builder(this)
                .setTitle("Kelola akun")
                .setSingleChoiceItems(names, checked, (d, w) -> sel[0] = w)
                .setPositiveButton("Pakai", (d, w) -> {
                    try { MsftAccountStore.setActive(this, accounts.get(sel[0]).id); }
                    catch (Throwable t) { Toast.makeText(this, "Gagal: " + t.getMessage(), Toast.LENGTH_LONG).show(); }
                    recreate();
                })
                .setNegativeButton("Hapus", (d, w) -> {
                    try { MsftAccountStore.remove(this, accounts.get(sel[0]).id); }
                    catch (Throwable t) { Toast.makeText(this, "Gagal: " + t.getMessage(), Toast.LENGTH_LONG).show(); }
                    recreate();
                })
                .setNeutralButton("Tambah akun", (d, w) ->
                        startActivityForResult(new Intent(this, MsftLoginActivity.class), 1001))
                .show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 1001) {
            // Refresh setelah login — restart activity
            recreate();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        Log.dumpLogcat();   // simpan logcat sesi sebelumnya (termasuk crash native)
        Log.dumpAppFiles(); // V0.0.83: daftar file XAL di filesDir + prefs
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        boolean ok = res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED;
        Log.refresh();
        Log.i("izin storage: " + (ok ? "diberikan" : "ditolak"));
    }
}
