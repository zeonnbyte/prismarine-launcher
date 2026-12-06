package com.prismarine.launcher;

import android.app.NativeActivity;
import android.os.Bundle;
import java.io.File;

/**
 * NativeActivity (proses :game) yang menjalankan libminecraftpe.so milik Minecraft asli.
 *
 * TODO (bagian terberat): libminecraftpe.so memanggil balik class Java bawaan Minecraft
 * (com.mojang.minecraftpe.MainActivity, HardwareInformation, dll) lewat JNI. Class itu harus
 * tersedia di classloader launcher dan asset-nya harus terbaca. Dicocokkan per versi Minecraft.
 */
public class GameActivity extends NativeActivity {
    @Override public String getPackageName() { return MinecraftLoader.MC_PKG; }

    @Override protected void onCreate(Bundle b) {
        Log.i("GameActivity.onCreate");
        try {
            File dir = new File(getFilesDir(), "mclibs");
            Log.i("mclibs isi: " + java.util.Arrays.toString(dir.list()));
            ClassLoader cl = getClassLoader();
            boolean dexDone = false, ok = false;
            if (MinecraftLoader.direct != null && cl == MinecraftLoader.direct) {
                try {
                    if (!MinecraftLoader.pairipDone) MinecraftLoader.addMcDex(this, cl);
                    dexDone = true;
                    MinecraftLoader.addMcAssets(this);
                    MinecraftLoader.logPairip(this);
                    MinecraftLoader.pairipInit(this, cl);
                    MinecraftLoader.loadDirect(cl, MinecraftLoader.mcInfo(this), this);
                    ok = true;
                    Log.i("load langsung dari lib Minecraft asli OK");
                } catch (Throwable t) {
                    Log.e("load langsung gagal, pakai salinan mclibs", t);
                }
            } else {
                Log.i("classloader langsung tidak aktif: " + MinecraftLoader.directErr);
            }
            if (!ok) {
                if (!dexDone) MinecraftLoader.addMcDex(this, cl);
                MinecraftLoader.addNativePath(cl, dir);
                Log.i("addNativePath OK");
                MinecraftLoader.load(dir);
            }
            Log.i("semua lib ter-load");
            try {
                java.lang.reflect.Method m = android.content.res.AssetManager.class
                        .getDeclaredMethod("addAssetPath", String.class);
                m.setAccessible(true);
                Object r = m.invoke(getAssets(), MinecraftLoader.mcInfo(this).sourceDir);
                Log.i("addAssetPath -> " + r);
            } catch (Throwable t) {
                Log.e("addAssetPath gagal", t);
            }
        } catch (Throwable t) {
            Log.e("Gagal menyiapkan libminecraftpe", t);
            throw new RuntimeException(t);
        }
        Log.i("memanggil NativeActivity.onCreate");
        super.onCreate(b);
        Log.i("NativeActivity.onCreate selesai");
    }

    @Override protected void onStart()   { Log.i("GameActivity.onStart");   super.onStart(); }
    @Override protected void onResume()  { Log.i("GameActivity.onResume");  super.onResume(); }
    @Override protected void onPause()   { Log.i("GameActivity.onPause");   super.onPause(); }
    @Override protected void onDestroy() { Log.i("GameActivity.onDestroy"); super.onDestroy(); }
}
