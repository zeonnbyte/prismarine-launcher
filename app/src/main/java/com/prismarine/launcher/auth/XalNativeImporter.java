package com.prismarine.launcher.auth;

import android.content.Context;
import android.util.AtomicFile;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.raphimc.minecraftauth.bedrock.BedrockAuthManager;

import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * Skenario "login lewat game": saat belum ada akun launcher aktif, Storage pengganti mengarahkan
 * XAL native ke files/. Setelah user login Xbox di dalam game, file Xal.* muncul di sana.
 * Class ini membaca refresh token dari file itu, login ulang, lalu menyimpannya sebagai akun launcher.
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

    /** True kalau ada cache XAL hasil login game di files/ (bukan di files/xal/). */
    public static boolean hasNativeLoginData(Context ctx) {
        return new File(ctx.getApplicationContext().getFilesDir(), PREFIX + "Default.json").isFile();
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
                callback.onError(MsftAuthManager.describeError(t));
            } finally {
                RUNNING.set(false);
            }
        }, "xal-native-import").start();
    }

    private static MsftAccountStore.MsftAccount importNow(Context ctx) throws Exception {
        File filesDir = ctx.getFilesDir();
        File defaultFile = new File(filesDir, PREFIX + "Default.json");
        if (!defaultFile.isFile()) return null;

        String fileId = stringField(readJson(defaultFile), "default");
        if (fileId.isEmpty()) return null;

        String b64 = android.util.Base64.encodeToString(fileId.getBytes(StandardCharsets.UTF_8),
                android.util.Base64.URL_SAFE | android.util.Base64.NO_PADDING | android.util.Base64.NO_WRAP);
        File msaFile = new File(filesDir, PREFIX + "Msa." + b64 + ".json");
        if (!msaFile.isFile()) {
            com.prismarine.launcher.Log.i("XalNativeImporter: file Msa belum ada, dilewati");
            return null;
        }
        String refreshToken = stringField(readJson(msaFile), "refresh_token");
        if (refreshToken.isEmpty()) {
            com.prismarine.launcher.Log.i("XalNativeImporter: refresh_token kosong, dilewati");
            return null;
        }

        BedrockAuthManager authManager = MsftAuthManager.loginWithRefreshToken(refreshToken);
        MsftAccountStore.MsftAccount account = MsftAuthManager.saveFreshLogin(ctx, authManager);
        cleanNativeFiles(filesDir);
        com.prismarine.launcher.Log.i("XalNativeImporter: akun dari game tersimpan");
        return account;
    }

    /** Hapus hanya file XAL di files/ (bukan subfolder xal/). Dipanggil setelah import sukses. */
    private static void cleanNativeFiles(File filesDir) {
        File[] files = filesDir.listFiles();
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
