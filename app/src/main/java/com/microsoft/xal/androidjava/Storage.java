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

public class Storage {
    public static String getStoragePath(Context context) {
        Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        String result = app.getFilesDir().getPath();
        boolean takeover = false;
        try {
            String json = app.getSharedPreferences("feature_settings", Context.MODE_MULTI_PROCESS).getString("settings_json", null);
            if (json != null) takeover = new JSONObject(json).optBoolean("launcherManagedMcLoginEnabled", false);
        } catch (Throwable ignored) { }
        if (takeover) {
            try {
                File xalRoot = new File(app.getFilesDir(), "xal");
                if (!xalRoot.exists()) xalRoot.mkdirs();
                result = xalRoot.getAbsolutePath();
                String userId = activeMsUserId(xalRoot);
                if (userId != null && !userId.isEmpty()) {
                    String b64 = Base64.encodeToString(userId.getBytes(StandardCharsets.UTF_8),
                            Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
                    File userDir = new File(xalRoot, b64);
                    if (!userDir.exists()) userDir.mkdirs();
                    result = userDir.getAbsolutePath();
                }
            } catch (Throwable ignored) { }
        }
        try { com.prismarine.launcher.Log.i("Storage.getStoragePath takeover=" + takeover + " -> " + result); } catch (Throwable ignored) { }
        return result;
    }

    private static String activeMsUserId(File xalRoot) {
        File f = new File(xalRoot, "Xal.Accounts.json");
        if (!f.exists() && !new File(f.getPath() + ".bak").exists()) return null;
        try (FileInputStream in = new AtomicFile(f).openRead(); ByteArrayOutputStream body = new ByteArrayOutputStream()) {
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
        } catch (Throwable ignored) { }
        return null;
    }
}
