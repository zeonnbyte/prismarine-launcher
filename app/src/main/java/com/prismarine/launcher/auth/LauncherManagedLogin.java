package com.prismarine.launcher.auth;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONObject;

public final class LauncherManagedLogin {
    private static final String TAG = "LauncherManagedLogin";
    private static final String SP_NAME = "feature_settings";
    private static final String KEY_JSON = "settings_json";

    private LauncherManagedLogin() {
    }

    public static void enable(Context ctx) {
        set(ctx, true);
    }

    /** Dipanggil saat game dibuka tanpa akun launcher, supaya game menampilkan login Xbox sendiri. */
    public static void disable(Context ctx) {
        set(ctx, false);
    }

    private static void set(Context ctx, boolean value) {
        try {
            SharedPreferences sp = ctx.getApplicationContext()
                    .getSharedPreferences(SP_NAME, Context.MODE_MULTI_PROCESS);
            String old = sp.getString(KEY_JSON, null);
            JSONObject json = (old != null && !old.isEmpty()) ? new JSONObject(old) : new JSONObject();
            json.put("launcherManagedMcLoginEnabled", value);
            if (!sp.edit().putString(KEY_JSON, json.toString()).commit()) {
                com.prismarine.launcher.Log.e("Gagal menyimpan settings_json");
            } else {
                com.prismarine.launcher.Log.i("launcherManagedMcLoginEnabled = " + value);
            }
        } catch (Exception e) {
            Log.e(TAG, "set() gagal", e);
        }
    }
}
