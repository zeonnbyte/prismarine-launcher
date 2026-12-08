package com.microsoft.xal.androidjava;

import android.content.Context;

/**
 * V0.0.122: sama persis dengan Storage asli Minecraft. Cache login XAL selalu di files/ milik app,
 * jadi game di launcher memakai sistem login bawaan Minecraft apa adanya (tombol Sign in di game).
 * Mode "launcherManagedMcLogin" (cache XAL palsu di files/xal/) sudah dibuang.
 */
public class Storage {
    public static String getStoragePath(Context context) {
        Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        String result = app.getFilesDir().getPath();
        try { com.prismarine.launcher.Log.i("Storage.getStoragePath -> " + result); } catch (Throwable ignored) { }
        return result;
    }
}
