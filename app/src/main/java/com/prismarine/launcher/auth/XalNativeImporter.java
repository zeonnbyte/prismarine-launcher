package com.prismarine.launcher.auth;

import android.content.Context;
import android.util.AtomicFile;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * Skenario "login lewat game". V0.0.120: akun TIDAK lagi di-login ulang lewat MinecraftAuth dan file
 * XAL milik game TIDAK dihapus. Game memakai cache XAL aslinya sendiri (persis Minecraft asli);
 * launcher cuma membaca nama gamertag/XUID dari cache itu untuk ditampilkan. Tanpa jaringan, jadi
 * tidak ada risiko merusak refresh token yang dipakai game.
 */
public final class XalNativeImporter {
    private static final String PREFIX = "Xal." + XalExporter.TITLE_ID + ".Production.";

    private static final java.util.concurrent.atomic.AtomicBoolean RUNNING =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private XalNativeImporter() {
    }

    public interface Callback {
        void onImported(MsftAccountStore.MsftAccount account);

        void onError(String message);
    }

    private static final String FLAG_PREFS = "prismarine_native_login";
    private static final String KEY_PENDING = "pending_native_login";

    /** True kalau ada cache XAL hasil login game di files/ (bukan di files/xal/). */
    public static boolean hasNativeLoginData(Context ctx) {
        return !currentUserId(ctx).isEmpty();
    }

    /** ID akun (isi "default" di Xal.*.Default.json) yang sekarang dipakai game, "" kalau tidak ada. */
    public static String currentUserId(Context ctx) {
        File f = new File(ctx.getApplicationContext().getFilesDir(), PREFIX + "Default.json");
        if (!f.isFile() && !new File(f.getPath() + ".bak").exists()) return "";
        try {
            return stringField(readJson(f), "default");
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * V0.0.121: user memilih "Login lewat game". Saat kembali ke launcher, akun dari game diimpor dan dipakai
     * walaupun masih ada akun launcher yang aktif (sebelumnya import hanya jalan kalau belum ada akun sama sekali).
     */
    public static void markPending(Context ctx) {
        ctx.getApplicationContext().getSharedPreferences(FLAG_PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_PENDING, true).commit();
    }

    public static void clearPending(Context ctx) {
        ctx.getApplicationContext().getSharedPreferences(FLAG_PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_PENDING, false).commit();
    }

    public static boolean isPending(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(FLAG_PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_PENDING, false);
    }

    public static void importAsync(Context ctx, Callback callback) {
        if (!RUNNING.compareAndSet(false, true)) return; // onResume bisa terpanggil dua kali
        final Context app = ctx.getApplicationContext();
        new Thread(() -> {
            try {
                MsftAccountStore.MsftAccount account = importNow(app);
                if (account != null) callback.onImported(account);
            } catch (Throwable t) {
                com.prismarine.launcher.Log.e("XalNativeImporter gagal", t);
                callback.onError(String.valueOf(t.getMessage()));
            } finally {
                RUNNING.set(false);
            }
        }, "xal-native-import").start();
    }

    private static MsftAccountStore.MsftAccount importNow(Context ctx) throws Exception {
        File filesDir = ctx.getFilesDir();
        File defaultFile = new File(filesDir, PREFIX + "Default.json");
        if (!defaultFile.isFile() && !new File(defaultFile.getPath() + ".bak").exists()) return null;

        String fileId = stringField(readJson(defaultFile), "default");
        if (fileId.isEmpty()) return null;

        String b64 = android.util.Base64.encodeToString(fileId.getBytes(StandardCharsets.UTF_8),
                android.util.Base64.URL_SAFE | android.util.Base64.NO_PADDING | android.util.Base64.NO_WRAP);
        String gamertag = "";
        String xuid = "";
        try {
            File userFile = new File(filesDir, PREFIX + "RETAIL.User." + b64 + ".json");
            if (userFile.isFile() || new File(userFile.getPath() + ".bak").exists()) {
                JsonObject user = readJson(userFile);
                JsonArray tokens = user.has("tokens") && user.get("tokens").isJsonArray() ? user.getAsJsonArray("tokens") : new JsonArray();
                for (JsonElement te : tokens) {
                    if (!te.isJsonObject()) continue;
                    JsonObject data = te.getAsJsonObject().has("TokenData") && te.getAsJsonObject().get("TokenData").isJsonObject()
                            ? te.getAsJsonObject().getAsJsonObject("TokenData") : null;
                    if (data == null || !data.has("DisplayClaims") || !data.get("DisplayClaims").isJsonObject()) continue;
                    JsonObject claims = data.getAsJsonObject("DisplayClaims");
                    if (!claims.has("xui") || !claims.get("xui").isJsonArray() || claims.getAsJsonArray("xui").size() == 0) continue;
                    JsonObject xui = claims.getAsJsonArray("xui").get(0).getAsJsonObject();
                    if (gamertag.isEmpty()) gamertag = stringField(xui, "gtg");
                    if (xuid.isEmpty()) xuid = stringField(xui, "xid");
                    if (!gamertag.isEmpty() && !xuid.isEmpty()) break;
                }
            }
        } catch (Throwable t) {
            com.prismarine.launcher.Log.e("XalNativeImporter: baca gamertag gagal (lanjut)", t);
        }
        if (gamertag.isEmpty()) gamertag = "Akun game";
        MsftAccountStore.MsftAccount account = MsftAccountStore.addNative(ctx, fileId, gamertag, xuid);
        clearPending(ctx);
        com.prismarine.launcher.Log.i("XalNativeImporter: akun dari game dicatat (" + gamertag + "), file XAL game dibiarkan");
        return account;
    }

    /** Hapus cache XAL milik game (dipanggil saat akun hasil login game dihapus dari launcher). */
    public static void deleteNativeFiles(Context ctx) {
        File[] files = ctx.getApplicationContext().getFilesDir().listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isFile() && f.getName().startsWith("Xal.")) f.delete();
        }
    }

    private static JsonObject readJson(File file) throws Exception {
        try (InputStreamReader reader = new InputStreamReader(
                new AtomicFile(file).openRead(), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }

    private static String stringField(JsonObject json, String key) {
        return json.has(key) && !json.get(key).isJsonNull() ? json.get(key).getAsString() : "";
    }
}
