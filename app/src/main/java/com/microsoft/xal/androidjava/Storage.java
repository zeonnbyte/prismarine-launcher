package com.microsoft.xal.androidjava;

import android.content.Context;
import android.util.AtomicFile;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;

/**
 * V0.0.102: pengganti Storage bawaan Minecraft (class launcher menang karena classloader parent-first).
 * XAL native membaca/menulis cache di path ini. Dengan akun aktif di launcher, path diarahkan ke
 * files/xal/<base64url(msUserId)>/ , tempat XalExporter menulis token, jadi akun launcher sampai ke game.
 * Tanpa akun aktif, balik ke files/ (perilaku asli Minecraft).
 */
public class Storage {
    public static String getStoragePath(Context context) {
        File filesDir = context.getApplicationContext().getFilesDir();
        String result = filesDir.getPath();
        try {
            File xalRoot = new File(filesDir, "xal");
            String userId = activeMsUserId(xalRoot);
            if (userId != null && !userId.isEmpty()) {
                String b64 = Base64.encodeToString(userId.getBytes(StandardCharsets.UTF_8),
                        Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
                File userDir = new File(xalRoot, b64);
                if (!userDir.exists()) userDir.mkdirs();
                result = userDir.getAbsolutePath();
            }
        } catch (Throwable ignored) {
        }
        try {
            com.prismarine.launcher.Log.i("Storage.getStoragePath -> " + result);
        } catch (Throwable ignored) {
        }
        return result;
    }

    private static String activeMsUserId(File xalRoot) {
        File accountsFile = new File(xalRoot, "Xal.Accounts.json");
        if (!accountsFile.exists() && !new File(accountsFile.getPath() + ".bak").exists()) return null;
        try (FileInputStream in = new AtomicFile(accountsFile).openRead();
             ByteArrayOutputStream body = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) body.write(buf, 0, n);
            JSONArray arr = new JSONArray(body.toString("UTF-8"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject a = arr.optJSONObject(i);
                if (a == null || !a.optBoolean("active", false)) continue;
                String id = a.optString("msUserId", "");
                if (!id.isEmpty()) return id;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
