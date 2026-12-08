package com.prismarine.launcher.auth;

import android.app.ActivityManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.AtomicFile;
import android.util.Base64;

import com.prismarine.launcher.Log;
import com.prismarine.launcher.MinecraftLoader;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * V0.0.122: akun = login bawaan Minecraft (XAL native) di dalam game.
 *
 * Launcher tidak lagi login sendiri (MinecraftAuth / WebView / device code) dan tidak lagi menulis
 * cache XAL palsu. Game di launcher login lewat tombol "Sign in" miliknya sendiri, persis seperti
 * Minecraft asli, dan menyimpan sesi di files/Xal.* + prefs com.microsoft.xal.crypto.
 * Kelas ini hanya MEMBACA cache itu (untuk menampilkan gamertag) dan bisa menghapusnya (sign out).
 */
public final class GameAccount {
    private static final String TITLE_ID = "1739947436";
    private static final String PREFIX = "Xal." + TITLE_ID + ".Production.";
    private static final String MIGRATION_PREFS = "prismarine_auth";
    private static final String KEY_MIGRATED = "native_only_v122";

    private GameAccount() { }

    /** Info akun yang sedang login di game. */
    public static final class Info {
        public final String userId;
        public final String gamertag;
        public final String xuid;

        Info(String userId, String gamertag, String xuid) {
            this.userId = userId;
            this.gamertag = gamertag;
            this.xuid = xuid;
        }

        public String displayName() {
            return gamertag != null && !gamertag.isEmpty() ? gamertag : "Akun Microsoft";
        }
    }

    /** Akun yang login di game sekarang, atau null kalau game belum login. Tanpa jaringan. */
    public static Info current(Context ctx) {
        File dir = ctx.getApplicationContext().getFilesDir();
        try {
            File def = new File(dir, PREFIX + "Default.json");
            if (!exists(def)) return null;
            String userId = readJson(def).optString("default", "");
            if (userId.isEmpty()) return null;

            String gamertag = "";
            String xuid = "";
            File user = new File(dir, PREFIX + "RETAIL.User." + b64(userId) + ".json");
            if (exists(user)) {
                JSONArray tokens = readJson(user).optJSONArray("tokens");
                if (tokens != null) {
                    for (int i = 0; i < tokens.length() && (gamertag.isEmpty() || xuid.isEmpty()); i++) {
                        JSONObject t = tokens.optJSONObject(i);
                        JSONObject data = t == null ? null : t.optJSONObject("TokenData");
                        JSONObject claims = data == null ? null : data.optJSONObject("DisplayClaims");
                        JSONArray xui = claims == null ? null : claims.optJSONArray("xui");
                        JSONObject x = xui == null || xui.length() == 0 ? null : xui.optJSONObject(0);
                        if (x == null) continue;
                        if (gamertag.isEmpty()) gamertag = x.optString("gtg", "");
                        if (xuid.isEmpty()) xuid = x.optString("xid", "");
                    }
                }
            }
            return new Info(userId, gamertag, xuid);
        } catch (Throwable t) {
            Log.e("GameAccount: baca cache XAL gagal", t);
            return null;
        }
    }

    /**
     * Sign out: tutup proses game (kalau jalan) lalu hapus cache login XAL, persis seperti keluar akun
     * di Minecraft. Kunci perangkat (com.microsoft.xal.crypto) dibiarkan, sama seperti Minecraft asli.
     */
    public static void signOut(Context ctx) {
        killGameProcess(ctx);
        File[] files = ctx.getApplicationContext().getFilesDir().listFiles();
        int n = 0;
        if (files != null) for (File f : files) {
            if (f.isFile() && f.getName().startsWith("Xal.") && f.delete()) n++;
        }
        Log.i("GameAccount.signOut: " + n + " file Xal.* dihapus");
    }

    /** Tutup proses game launcher (com.mojang.minecraftpe milik launcher, uid sama) supaya XAL tidak menulis ulang cache. */
    public static void killGameProcess(Context ctx) {
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            List<ActivityManager.RunningAppProcessInfo> procs = am == null ? null : am.getRunningAppProcesses();
            if (procs == null) return;
            int myPid = android.os.Process.myPid();
            int myUid = android.os.Process.myUid();
            for (ActivityManager.RunningAppProcessInfo p : procs) {
                if (p.pid == myPid || p.uid != myUid) continue;
                if (MinecraftLoader.MC_PKG.equals(p.processName) || p.processName.endsWith(":game")) {
                    Log.i("GameAccount: tutup proses game pid=" + p.pid);
                    android.os.Process.killProcess(p.pid);
                }
            }
        } catch (Throwable t) {
            Log.e("GameAccount: tutup proses game gagal", t);
        }
    }

    /**
     * Sekali saja saat update ke V0.0.122: buang sisa sistem login launcher lama (akun MinecraftAuth,
     * cache XAL palsu di files/xal/, kunci perangkat palsu, flag takeover). Cache login asli game
     * (files/Xal.* + com.microsoft.xal.crypto) TIDAK disentuh, jadi yang sudah login di game tetap login.
     */
    public static void migrateToNativeLogin(Context ctx) {
        Context app = ctx.getApplicationContext();
        SharedPreferences flag = app.getSharedPreferences(MIGRATION_PREFS, Context.MODE_PRIVATE);
        if (flag.getBoolean(KEY_MIGRATED, false)) return;
        try {
            killGameProcess(app);
            deleteRecursive(new File(app.getFilesDir(), "xal"));
            for (String name : new String[]{"org.prismarine.xal.crypto", "com.prismarine.xal.crypto",
                    "prismarine_msa_userid", "prismarine_native_login"}) {
                app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit();
                new File(app.getApplicationInfo().dataDir, "shared_prefs/" + name + ".xml").delete();
            }
            SharedPreferences fs = app.getSharedPreferences("feature_settings", Context.MODE_MULTI_PROCESS);
            String json = fs.getString("settings_json", null);
            if (json != null) {
                JSONObject o = new JSONObject(json);
                o.remove("launcherManagedMcLoginEnabled");
                fs.edit().putString("settings_json", o.toString()).commit();
            }
            Log.i("GameAccount: migrasi ke login bawaan Minecraft selesai");
        } catch (Throwable t) {
            Log.e("GameAccount: migrasi gagal (lanjut)", t);
        }
        flag.edit().putBoolean(KEY_MIGRATED, true).commit();
    }

    /**
     * V0.0.124: reset bersih state XAL sekali saja. Sisa cache palsu (files/Xal.*) dan kunci perangkat
     * lama (com.microsoft.xal.crypto) dari versi V0.0.100-V0.0.121 bisa tidak cocok satu sama lain, dan
     * XAL native menolaknya (Mooshroom). Dihapus semua supaya XAL asli Minecraft membuat ulang kunci
     * perangkat + cache dari nol saat Sign in di dalam game.
     */
    public static void resetXalOnce(Context ctx) {
        Context app = ctx.getApplicationContext();
        SharedPreferences flag = app.getSharedPreferences(MIGRATION_PREFS, Context.MODE_PRIVATE);
        if (flag.getBoolean("xalResetV124", false)) return;
        try {
            killGameProcess(app);
            File[] files = app.getFilesDir().listFiles();
            int n = 0;
            if (files != null) for (File f : files) {
                if (f.isFile() && f.getName().startsWith("Xal.") && f.delete()) n++;
            }
            deleteRecursive(new File(app.getFilesDir(), "xal"));
            app.getSharedPreferences("com.microsoft.xal.crypto", Context.MODE_PRIVATE).edit().clear().commit();
            new File(app.getApplicationInfo().dataDir, "shared_prefs/com.microsoft.xal.crypto.xml").delete();
            Log.i("GameAccount.resetXalOnce: " + n + " file Xal.* + kunci perangkat dihapus");
        } catch (Throwable t) {
            Log.e("GameAccount: resetXalOnce gagal (lanjut)", t);
        }
        flag.edit().putBoolean("xalResetV124", true).commit();
    }

    private static boolean exists(File f) {
        return f.isFile() || new File(f.getPath() + ".bak").isFile();
    }

    private static String b64(String s) {
        return Base64.encodeToString(s.getBytes(StandardCharsets.UTF_8),
                Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
    }

    private static JSONObject readJson(File f) throws Exception {
        try (InputStream in = new AtomicFile(f).openRead(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return new JSONObject(out.toString("UTF-8"));
        }
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRecursive(k);
        f.delete();
    }
}
