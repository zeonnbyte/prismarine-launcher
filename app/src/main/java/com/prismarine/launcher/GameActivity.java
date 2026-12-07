package com.prismarine.launcher;

import android.app.Activity;

/**
 * V0.0.48: HANYA placeholder untuk manifest (resolusi Intent + proses :game).
 * Instance yang BENERAN dibuat Android bukan class ini — MinecraftLoader.installActivityRedirect()
 * (dipasang di App.attachBaseContext) meng-hijack Instrumentation.newActivity() supaya begitu
 * Android mau instantiate GameActivity, yang dikembalikan adalah com.mojang.minecraftpe.MainActivity
 * ASLI (dari dex Minecraft). Alasan: libminecraftpe.so TIDAK export ANativeActivity_onCreate
 * (dicek lewat readelf), jadi Minecraft ini tidak didesain jalan lewat android.app.NativeActivity;
 * MainActivity Java asli-lah yang tahu cara memanggil native method engine dengan benar.
 *
 * onCreate() di bawah ini praktis tidak akan pernah terpanggil pada kondisi normal
 * (redirect gagal / fallback) — makanya dibiarkan simpel, bukan NativeActivity lagi supaya
 * tidak ikut mencoba cari ANativeActivity_onCreate yang memang tidak ada.
 */
public class GameActivity extends Activity {
    @Override public String getPackageName() { return MinecraftLoader.spoofedPkg(super.getPackageName()); }
}
